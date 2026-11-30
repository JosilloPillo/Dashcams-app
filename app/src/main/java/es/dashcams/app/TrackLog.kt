package es.dashcams.app

import java.io.File

/**
 * Ruta, velocidad y golpes de cada tramo de vídeo, para el reproductor y el informe.
 *
 * Mientras se graba se guardan en memoria los últimos minutos de GPS y de golpes. Al cerrarse cada
 * tramo se escribe un fichero de texto al lado del vídeo, con el mismo nombre y la extensión .ruta.
 * Se mueve y se borra junto con su vídeo (ver ClipStorage). No sale nunca del móvil.
 *
 * Formato, una línea por dato:
 *   P,hora_ms,latitud,longitud,km/h   (km/h = -1 si el GPS no da velocidad)
 *   G,hora_ms,fuerza_en_g
 */
object TrackLog {

    class Point(val time: Long, val lat: Double, val lon: Double, val kmh: Float)
    class Impact(val time: Long, val g: Float)

    class Track(val points: List<Point>, val impacts: List<Impact>) {
        val hasRoute: Boolean get() = points.size >= 2
        val maxKmh: Float get() = points.maxOfOrNull { it.kmh } ?: -1f

        /** Metros recorridos (suma de los tramos entre puntos de GPS). */
        val distanceM: Double
            get() {
                var d = 0.0
                for (i in 1 until points.size) d += meters(points[i - 1], points[i])
                return d
            }

        /** Punto más cercano a [time] (o null si no hay GPS). */
        fun pointAt(time: Long): Point? = points.minByOrNull { kotlin.math.abs(it.time - time) }
    }

    /** Distancia en metros entre dos puntos (fórmula del semiverseno). */
    fun meters(a: Point, b: Point): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val h = kotlin.math.sin(dLat / 2).let { it * it } +
            kotlin.math.cos(Math.toRadians(a.lat)) * kotlin.math.cos(Math.toRadians(b.lat)) *
            kotlin.math.sin(dLon / 2).let { it * it }
        return 2 * r * kotlin.math.asin(kotlin.math.sqrt(h.coerceIn(0.0, 1.0)))
    }

    /** Se guarda en memoria algo más de lo que dura un tramo, por si se cierra con retraso. */
    private const val KEEP_MS = 4 * 60_000L

    private val points = ArrayDeque<Point>()
    private val impacts = ArrayDeque<Impact>()

    @Synchronized
    fun addPoint(lat: Double, lon: Double, kmh: Float) {
        val now = System.currentTimeMillis()
        points.addLast(Point(now, lat, lon, kmh))
        prune(now)
    }

    @Synchronized
    fun addImpact(g: Float) {
        val now = System.currentTimeMillis()
        impacts.addLast(Impact(now, g))
        prune(now)
    }

    private fun prune(now: Long) {
        while (points.isNotEmpty() && now - points.first().time > KEEP_MS) points.removeFirst()
        while (impacts.isNotEmpty() && now - impacts.first().time > KEEP_MS) impacts.removeFirst()
    }

    /** Fichero de datos de un vídeo: dashcams.es_…_F.mp4 → dashcams.es_…_F.ruta */
    fun sidecar(video: File): File = File(video.parentFile, video.name.removeSuffix(".mp4") + ".ruta")

    /** Al cerrarse un tramo: escribe al lado del vídeo lo registrado desde que empezó. */
    fun writeFor(video: File) {
        val start = ClipNames.timeOf(video) - 1_000L
        val end = System.currentTimeMillis() + 1_000L
        val (pts, imp) = synchronized(this) {
            points.filter { it.time in start..end } to impacts.filter { it.time in start..end }
        }
        if (pts.isEmpty() && imp.isEmpty()) return
        try {
            sidecar(video).bufferedWriter().use { w ->
                pts.forEach { w.write("P,${it.time},${it.lat},${it.lon},${it.kmh}\n") }
                imp.forEach { w.write("G,${it.time},${it.g}\n") }
            }
        } catch (e: Exception) {
            // Sin ruta el vídeo sigue valiendo: no es grave
        }
    }

    /** Lee los datos de un vídeo, o null si no tiene (GPS apagado o versión antigua de la app). */
    fun read(video: File): Track? {
        val file = sidecar(video)
        if (!file.exists()) return null
        val pts = mutableListOf<Point>()
        val imp = mutableListOf<Impact>()
        try {
            file.forEachLine { line ->
                val f = line.split(',')
                when {
                    f.size >= 5 && f[0] == "P" -> {
                        val t = f[1].toLongOrNull()
                        val lat = f[2].toDoubleOrNull()
                        val lon = f[3].toDoubleOrNull()
                        if (t != null && lat != null && lon != null) {
                            pts.add(Point(t, lat, lon, f[4].toFloatOrNull() ?: -1f))
                        }
                    }
                    f.size >= 3 && f[0] == "G" -> {
                        val t = f[1].toLongOrNull()
                        val g = f[2].toFloatOrNull()
                        if (t != null && g != null) imp.add(Impact(t, g))
                    }
                }
            }
        } catch (e: Exception) {
            return null
        }
        if (pts.isEmpty() && imp.isEmpty()) return null
        return Track(pts.sortedBy { it.time }, imp.sortedBy { it.time })
    }
}
