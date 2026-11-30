package es.dashcams.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.media.MediaMetadataRetriever
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Informe en PDF de un clip, para el seguro, la policía o para guardarlo: fecha y hora, imágenes
 * del vídeo, velocidad, golpes detectados, lugar y recorrido. Se crea en el móvil y solo sale de él
 * si el usuario lo comparte. Tarda unos segundos: llamarlo fuera del hilo principal.
 */
object IncidentReport {

    private const val PAGE_W = 595 // A4 en puntos
    private const val PAGE_H = 842
    private const val MARGIN = 40f

    private val navy = Color.parseColor("#1F2147")
    private val soft = Color.parseColor("#B31F2147")
    private val red = Color.parseColor("#C8161D")
    private val yellow = Color.parseColor("#FFD84A")

    fun create(context: Context, video: File, track: TrackLog.Track?): File {
        val clipStart = ClipNames.timeOf(video)
        val clock = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        val retriever = MediaMetadataRetriever()
        val doc = PdfDocument()
        try {
            retriever.setDataSource(video.absolutePath)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                ?: 60_000L
            val firstImpact = track?.impacts?.firstOrNull()
            val impactAt = firstImpact?.let { (it.time - clipStart).coerceIn(0L, duration) }
            val last = (duration - 300L).coerceAtLeast(0L)
            val frameTimes = if (impactAt != null) {
                listOf(impactAt - 3_000L, impactAt - 1_000L, impactAt + 1_000L, impactAt + 3_000L)
            } else {
                listOf(0.1, 0.4, 0.7, 0.95).map { (duration * it).toLong() }
            }.map { it.coerceIn(0L, last) }

            // ---- Página 1: datos e imágenes ----
            val page1 = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, 1).create())
            val c = page1.canvas
            var y = header(c, context.getString(R.string.report_title), ClipNames.title(video))

            val rows = mutableListOf<Pair<String, String>>()
            rows += context.getString(R.string.report_date) to ClipNames.title(video)
            rows += context.getString(R.string.report_camera) to ClipNames.cameraText(context, video)
            rows += context.getString(R.string.report_duration) to formatDuration(duration)
            rows += context.getString(R.string.report_file) to video.name
            val maxKmh = track?.maxKmh ?: -1f
            rows += context.getString(R.string.report_max_speed) to
                if (maxKmh >= 0f) "${maxKmh.toInt()} km/h" else context.getString(R.string.report_no_gps)
            rows += context.getString(R.string.report_impacts) to
                if (track == null || track.impacts.isEmpty()) context.getString(R.string.report_none)
                else track.impacts.joinToString("  ·  ") {
                    context.getString(
                        R.string.report_impact_item,
                        clock.format(Date(it.time)),
                        String.format(Locale.getDefault(), "%.1f", it.g)
                    )
                }
            // Lugar: el del golpe, o el del principio del clip
            val placeTime = firstImpact?.time ?: clipStart
            val place = track?.pointAt(placeTime)
            if (place != null) {
                val coords = String.format(Locale.US, "%.5f, %.5f", place.lat, place.lon)
                rows += context.getString(R.string.report_place) to coords
                rows += "" to "https://maps.google.com/?q=" + String.format(Locale.US, "%.6f,%.6f", place.lat, place.lon)
                if (place.kmh >= 0f && firstImpact != null) {
                    rows += context.getString(R.string.report_speed_at_impact) to "${place.kmh.toInt()} km/h"
                }
            } else {
                rows += context.getString(R.string.report_place) to context.getString(R.string.report_no_gps)
            }
            y = table(c, rows, y)

            // Imágenes del vídeo (2 x 2)
            y += 18f
            y = sectionTitle(c, context.getString(R.string.report_frames), y)
            val cellW = (PAGE_W - 2 * MARGIN - 12f) / 2f
            val cellH = cellW * 9f / 16f
            val caption = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = soft; textSize = 9f }
            frameTimes.forEachIndexed { i, t ->
                val col = i % 2
                val row = i / 2
                val left = MARGIN + col * (cellW + 12f)
                val top = y + row * (cellH + 22f)
                val rect = RectF(left, top, left + cellW, top + cellH)
                val frame = try {
                    retriever.getFrameAtTime(t * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST)
                } catch (e: Exception) {
                    null
                }
                if (frame != null) {
                    drawFrame(c, frame, rect)
                    frame.recycle()
                } else {
                    c.drawRect(rect, Paint().apply { color = Color.parseColor("#EEEEF3") })
                }
                var label = clock.format(Date(clipStart + t))
                if (impactAt != null && i == 1) label += "  ← " + context.getString(R.string.report_frame_before)
                if (impactAt != null && i == 2) label += "  ← " + context.getString(R.string.report_frame_after)
                c.drawText(label, left, top + cellH + 13f, caption)
            }
            footer(c, context, 1)
            doc.finishPage(page1)

            // ---- Página 2: velocidad y recorrido ----
            val page2 = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, 2).create())
            val c2 = page2.canvas
            y = header(c2, context.getString(R.string.report_title), ClipNames.title(video))
            y = sectionTitle(c2, context.getString(R.string.report_speed), y)
            val graph = RectF(MARGIN, y, PAGE_W - MARGIN, y + 170f)
            box(c2, graph)
            Charts.drawSpeed(
                c2, RectF(graph.left + 8f, graph.top + 6f, graph.right - 8f, graph.bottom - 8f),
                track, clipStart, duration, -1L, Charts.LIGHT, 1f, context.getString(R.string.report_no_gps)
            )
            y = graph.bottom + 26f
            y = sectionTitle(c2, context.getString(R.string.report_route), y)
            val route = RectF(MARGIN, y, PAGE_W - MARGIN, y + 300f)
            box(c2, route)
            Charts.drawRoute(
                c2, route, track, firstImpact?.time ?: -1L, Charts.LIGHT, 1.2f,
                context.getString(R.string.report_no_gps), context.getString(R.string.report_route_still)
            )
            y = route.bottom + 14f
            val legend = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = soft; textSize = 9f }
            c2.drawText(context.getString(R.string.report_route_legend), MARGIN, y, legend)

            y += 30f
            val note = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = soft; textSize = 9.5f }
            wrap(context.getString(R.string.report_note), PAGE_W - 2 * MARGIN, note).forEach { line ->
                c2.drawText(line, MARGIN, y, note)
                y += 13f
            }
            footer(c2, context, 2)
            doc.finishPage(page2)

            val dir = File(context.cacheDir, "informes").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() } // solo el último: no se acumulan
            val out = File(dir, "informe_" + video.name.removeSuffix(".mp4") + ".pdf")
            out.outputStream().use { doc.writeTo(it) }
            return out
        } finally {
            doc.close()
            try {
                retriever.release()
            } catch (e: Exception) {
            }
        }
    }

    /** Banda azul marino con el título; devuelve dónde empieza el contenido. */
    private fun header(c: Canvas, title: String, subtitle: String): Float {
        val band = Paint().apply { color = navy }
        c.drawRect(0f, 0f, PAGE_W.toFloat(), 78f, band)
        c.drawRect(0f, 78f, PAGE_W.toFloat(), 82f, Paint().apply { color = yellow })
        val t = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 22f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        c.drawText(title, MARGIN, 40f, t)
        val s = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#CCFFFFFF"); textSize = 11f }
        c.drawText(subtitle, MARGIN, 60f, s)
        val brand = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = yellow
            textSize = 11f
            textAlign = Paint.Align.RIGHT
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        c.drawText("Dashcams España · dashcams.es", PAGE_W - MARGIN, 40f, brand)
        return 112f
    }

    private fun sectionTitle(c: Canvas, text: String, y: Float): Float {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = navy
            textSize = 13f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        c.drawText(text, MARGIN, y, p)
        return y + 12f
    }

    private fun table(c: Canvas, rows: List<Pair<String, String>>, startY: Float): Float {
        val key = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = soft
            textSize = 10.5f
        }
        val value = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = navy
            textSize = 11f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val valueX = MARGIN + 150f
        val valueW = PAGE_W - MARGIN - valueX
        var y = startY
        for ((k, v) in rows) {
            c.drawText(k, MARGIN, y, key)
            val lines = wrap(v, valueW, value)
            lines.forEach { line ->
                c.drawText(line, valueX, y, value)
                y += 15f
            }
            y += 3f
        }
        return y
    }

    private fun box(c: Canvas, r: RectF) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F4F4F8")
        }
        c.drawRoundRect(r, 8f, 8f, p)
    }

    private fun footer(c: Canvas, context: Context, page: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = soft; textSize = 8.5f }
        val now = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date())
        c.drawText(context.getString(R.string.report_generated, now), MARGIN, PAGE_H - 24f, p)
        p.textAlign = Paint.Align.RIGHT
        c.drawText(context.getString(R.string.report_page, page), PAGE_W - MARGIN, PAGE_H - 24f, p)
    }

    /** Imagen del vídeo ajustada al hueco, sin deformarla. */
    private fun drawFrame(c: Canvas, frame: Bitmap, rect: RectF) {
        val scale = minOf(rect.width() / frame.width, rect.height() / frame.height)
        val w = frame.width * scale
        val h = frame.height * scale
        val dst = RectF(rect.centerX() - w / 2, rect.centerY() - h / 2, rect.centerX() + w / 2, rect.centerY() + h / 2)
        c.drawRect(rect, Paint().apply { color = Color.BLACK })
        c.drawBitmap(frame, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
    }

    private fun wrap(text: String, width: Float, paint: Paint): List<String> {
        val out = mutableListOf<String>()
        var line = ""
        for (word in text.split(' ')) {
            val candidate = if (line.isEmpty()) word else "$line $word"
            if (paint.measureText(candidate) <= width || line.isEmpty()) {
                line = candidate
            } else {
                out += line
                line = word
            }
        }
        if (line.isNotEmpty()) out += line
        return out
    }

    private fun formatDuration(ms: Long): String {
        val s = ms / 1000
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    }
}
