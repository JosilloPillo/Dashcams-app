package es.dashcams.app

import android.content.Context
import android.os.Environment
import android.os.StatFs
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dónde viven los vídeos. Todo se queda en el móvil, en la carpeta privada de la app:
 *  - bucle/      tramos de 1 minuto que se van borrando solos (los más viejos primero)
 *  Nombres (al estilo de Vantrue): dashcams.es_2026-11-24_22-07-15_0008_N_F.mp4
 *    fecha y hora de inicio · número de grabación (el mismo en F e I del mismo minuto) ·
 *    N normal / E evento · F carretera / I interior
 *  - guardados/  clips que el usuario ha guardado; el bucle nunca los toca
 */
class ClipStorage(context: Context) {

    private val root: File =
        context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: File(context.filesDir, "Movies")

    val loopDir: File = File(root, "bucle").apply { mkdirs() }
    val savedDir: File = File(root, "guardados").apply { mkdirs() }

    private val prefs = context.applicationContext.getSharedPreferences("ajustes", Context.MODE_PRIVATE)
    /** Nombres que el usuario pone a sus eventos (solo en la app: el fichero no cambia de nombre). */
    private val names = context.applicationContext.getSharedPreferences("nombres_eventos", Context.MODE_PRIVATE)

    /** Nombre puesto por el usuario al evento de este clip, o null. */
    fun nameOf(clip: File): String? = names.getString(clip.name, null)?.takeIf { it.isNotBlank() }

    /** Pone (o quita, si [name] está vacío) el nombre a todos los clips de un evento. */
    fun setName(clips: List<File>, name: String?) {
        val edit = names.edit()
        for (c in clips) {
            if (name.isNullOrBlank()) edit.remove(c.name) else edit.putString(c.name, name.trim())
        }
        edit.apply()
    }

    /**
     * El tramo de justo antes y el de justo después de [group], de cada cámara (en el bucle o
     * guardados aparte), por si el suceso quedó partido y el usuario quiere añadirlos al compartir.
     * Solo el más cercano por cada lado, y sin vídeos vacíos. Del más viejo al más nuevo.
     */
    fun neighbors(group: List<File>, exclude: Set<File> = emptySet()): List<File> {
        if (group.isEmpty()) return emptyList()
        val start = group.minOf { ClipNames.timeOf(it) }
        val end = group.maxOf { ClipNames.timeOf(it) }
        val candidates = (loopSegments() + savedClips())
            .filter { it !in group && it !in exclude && it.length() >= MIN_USEFUL_BYTES }
        val result = mutableListOf<File>()
        for (cam in group.map { ClipNames.cameraBadge(it) }.toSet()) {
            val sameCam = candidates.filter { ClipNames.cameraBadge(it) == cam }
            sameCam.filter { ClipNames.timeOf(it) in (start - NEIGHBOR_MS) until start }
                .maxByOrNull { ClipNames.timeOf(it) }?.let { result += it }
            sameCam.filter { ClipNames.timeOf(it) in (end + 1)..(end + NEIGHBOR_MS) }
                .minByOrNull { ClipNames.timeOf(it) }?.let { result += it }
        }
        return result.sortedWith(compareBy<File> { ClipNames.timeOf(it) }.thenBy { ClipNames.cameraBadge(it) })
    }

    /** Espacio máximo para la grabación normal (se elige en Ajustes; 3 GB de serie). */
    fun loopLimitBytes(): Long = prefs.getInt(KEY_LIMIT_GB, 3).toLong() * GB

    fun setLoopLimitGb(gb: Int) {
        prefs.edit().putInt(KEY_LIMIT_GB, gb).apply()
    }

    fun loopLimitGb(): Int = prefs.getInt(KEY_LIMIT_GB, 3)

    fun loopUsedBytes(): Long = loopSegments().sumOf { it.length() }

    /** Siguiente número de grabación: 0001 … 9999 y vuelta a empezar. */
    @Synchronized
    fun nextSeq(): Int {
        val n = prefs.getInt(KEY_SEQ, 0) % 9999 + 1
        prefs.edit().putInt(KEY_SEQ, n).apply()
        return n
    }

    /** Fichero para el siguiente tramo: "dashcams.es_2026-11-24_22-07-15_0008_N_F.mp4". */
    fun newSegmentFile(camTag: String, seq: Int): File {
        val base = PREFIX + stamp(System.currentTimeMillis())
        val tail = "_%04d_N_%s.mp4".format(Locale.US, seq, camTag)
        var file = File(loopDir, base + tail)
        var n = 1
        while (file.exists()) {
            file = File(loopDir, "$base-$n$tail")
            n++
        }
        return file
    }

    /** Tramos del bucle, del más viejo al más nuevo. */
    fun loopSegments(): List<File> =
        loopDir.listFiles { f -> f.isFile && f.name.endsWith(".mp4") }
            ?.sortedWith(compareBy<File> { ClipNames.timeOf(it) }.thenBy { it.name })
            ?: emptyList()

    /** Clips guardados por orden de tiempo, lo más reciente primero (carretera antes que interior). */
    fun savedClips(): List<File> =
        savedDir.listFiles { f -> f.isFile && f.name.endsWith(".mp4") }
            ?.sortedWith(
                compareByDescending<File> { ClipNames.timeOf(it) }
                    .thenBy { ClipNames.part(it) ?: 0 }
                    .thenBy { ClipNames.cameraBadge(it) }
            )
            ?: emptyList()

    /** Mueve un tramo terminado a "guardados" para que el bucle no lo borre. */
    fun protect(segment: File, eventStamp: String, part: Int): File? {
        if (!segment.exists() || segment.length() == 0L) return null
        val target = if (segment.name.contains("_N_")) {
            // Nombre actual: se queda igual, solo cambia la N (normal) por la E (evento)
            File(savedDir, segment.name.replace("_N_", "_E_"))
        } else {
            // Tramos de versiones antiguas
            val cam = ClipNames.camera(segment)
            val suffix = if (cam.isEmpty()) "" else "_$cam"
            File(savedDir, "${PREFIX}evento_${eventStamp}_parte$part$suffix.mp4")
        }
        return move(segment, target)
    }

    /**
     * Quita la protección: el clip vuelve a «Bucle» y el bucle lo borrará cuando haga
     * falta espacio (enseguida, si es más antiguo que lo que se está grabando y el espacio está lleno).
     */
    fun unprotect(clip: File): File? {
        if (!clip.exists() || clip.parentFile != savedDir) return null
        return move(clip, File(loopDir, clip.name.replace("_E_", "_N_")))
    }

    fun isProtected(clip: File): Boolean = clip.parentFile == savedDir

    /** Mueve un vídeo y su fichero de ruta. */
    private fun move(from: File, to: File): File? {
        val moved = if (from.renameTo(to)) true else try {
            from.copyTo(to, overwrite = true)
            from.delete()
            true
        } catch (e: Exception) {
            false
        }
        if (!moved) return null
        val route = TrackLog.sidecar(from)
        if (route.exists()) {
            val target = TrackLog.sidecar(to)
            if (!route.renameTo(target)) {
                try {
                    route.copyTo(target, overwrite = true)
                } catch (e: Exception) {
                }
                route.delete()
            }
        }
        return to
    }

    /** Borra un vídeo y su fichero de ruta. */
    fun delete(clip: File): Boolean {
        TrackLog.sidecar(clip).delete()
        names.edit().remove(clip.name).apply()
        return clip.delete() || !clip.exists()
    }

    /**
     * Borra los tramos más viejos del bucle mientras ocupen más de [maxBytes]
     * o quede poco espacio libre. Nunca borra los ficheros de [keep].
     */
    fun trimLoop(maxBytes: Long, minFreeBytes: Long, keep: Set<File>) {
        val segments = loopSegments()
        var total = segments.sumOf { it.length() }
        for (f in segments) {
            if (total <= maxBytes && freeBytes() >= minFreeBytes) break
            if (f in keep) continue
            val size = f.length()
            if (f.delete()) {
                total -= size
                TrackLog.sidecar(f).delete()
            }
        }
    }

    fun freeBytes(): Long = try {
        StatFs(root.path).availableBytes
    } catch (e: Exception) {
        Long.MAX_VALUE
    }

    companion object {
        /** Así empiezan todos los vídeos, para que quien los vea sepa de dónde salen. */
        const val PREFIX = "dashcams.es_"

        /**
         * Fecha y hora para los nombres: "2026-11-24_22-07-15" (año-mes-día_hora-minuto-segundo).
         * El año primero hace que en el ordenador o la galería salgan ordenados.
         */
        const val STAMP_FORMAT = "yyyy-MM-dd_HH-mm-ss"
        /** Un tramo dura un minuto: lo que empiece hasta 75 s antes o después cuenta como vecino. */
        private const val NEIGHBOR_MS = 75_000L
        /** Por debajo de esto un vídeo está vacío o roto (la cámara no llegó a grabar). */
        const val MIN_USEFUL_BYTES = 300L * 1024
        private const val KEY_SEQ = "numero_grabacion"
        private const val KEY_LIMIT_GB = "limite_bucle_gb"
        const val GB = 1024L * 1024 * 1024

        /** Opciones de Ajustes, en GB. */
        val LIMIT_OPTIONS = listOf(3, 8, 16, 32, 64)

        fun stamp(millis: Long): String =
            SimpleDateFormat(STAMP_FORMAT, Locale.US).format(Date(millis))
    }
}
