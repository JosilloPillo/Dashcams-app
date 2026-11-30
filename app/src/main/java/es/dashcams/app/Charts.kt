package es.dashcams.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/**
 * Gráfica de velocidad y dibujo del recorrido de un clip. Se usan en el reproductor (fondo oscuro)
 * y en el informe PDF (fondo blanco), por eso el dibujo va aparte de las vistas.
 */
object Charts {

    class Palette(
        val line: Int,
        val grid: Int,
        val text: Int,
        val impact: Int,
        val head: Int,
        val start: Int,
    )

    /** Por debajo de esto se considera que el coche no se ha movido en el clip. */
    private const val STILL_METERS = 25.0

    val DARK = Palette(
        line = Color.parseColor("#FFD84A"),
        grid = Color.parseColor("#33FFFFFF"),
        text = Color.parseColor("#B3FFFFFF"),
        impact = Color.parseColor("#E0262C"),
        head = Color.WHITE,
        start = Color.parseColor("#22A447"),
    )

    val LIGHT = Palette(
        line = Color.parseColor("#1F2147"),
        grid = Color.parseColor("#331F2147"),
        text = Color.parseColor("#B31F2147"),
        impact = Color.parseColor("#C8161D"),
        head = Color.parseColor("#F68B1F"),
        start = Color.parseColor("#22A447"),
    )

    /**
     * Velocidad a lo largo del clip. [position] < 0: sin línea de reproducción.
     * [unit] escala grosores y letras (densidad de pantalla en la app; ~1 en el PDF).
     */
    fun drawSpeed(
        c: Canvas, area: RectF, track: TrackLog.Track?, clipStart: Long, durationMs: Long,
        position: Long, palette: Palette, unit: Float, emptyText: String,
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.text
            textSize = 11f * unit
        }
        val speeds = track?.points?.filter { it.kmh >= 0f } ?: emptyList()
        val duration = when {
            durationMs > 0 -> durationMs
            speeds.isNotEmpty() -> max(1_000L, speeds.last().time - clipStart)
            else -> 60_000L
        }
        val labelW = text.measureText("000") + 6f * unit
        val left = area.left + labelW
        val right = area.right - 4f * unit
        val top = area.top + 8f * unit
        val bottom = area.bottom - 4f * unit
        val w = right - left
        val h = bottom - top

        // Escala: múltiplos de 20 km/h, mínimo 40
        val topKmh = max(40f, ((speeds.maxOfOrNull { it.kmh } ?: 0f) / 20f).toInt() * 20f + 20f)
        paint.color = palette.grid
        paint.strokeWidth = 1f * unit
        for (step in 0..2) {
            val kmh = topKmh * step / 2f
            val y = bottom - kmh / topKmh * h
            c.drawLine(left, y, right, y, paint)
            c.drawText(kmh.toInt().toString(), area.left, y + 4f * unit, text)
        }

        if (speeds.isEmpty()) {
            text.textAlign = Paint.Align.CENTER
            c.drawText(emptyText, (left + right) / 2f, (top + bottom) / 2f, text)
        } else {
            val path = Path()
            var started = false
            var lastT = 0L
            for (p in speeds) {
                val x = left + (p.time - clipStart).toFloat() / duration * w
                if (x < left - 1f || x > right + 1f) continue
                val y = bottom - min(p.kmh, topKmh) / topKmh * h
                // Sin señal unos segundos: la línea se corta
                if (!started || p.time - lastT > 5_000L) path.moveTo(x, y) else path.lineTo(x, y)
                started = true
                lastT = p.time
            }
            paint.style = Paint.Style.STROKE
            paint.color = palette.line
            paint.strokeWidth = 2.5f * unit
            paint.strokeJoin = Paint.Join.ROUND
            c.drawPath(path, paint)
            paint.style = Paint.Style.FILL
        }

        // Golpes: línea roja
        track?.impacts?.forEach { g ->
            val x = left + (g.time - clipStart).toFloat() / duration * w
            if (x in left..right) {
                paint.color = palette.impact
                paint.strokeWidth = 2f * unit
                c.drawLine(x, top, x, bottom, paint)
                c.drawCircle(x, top, 4f * unit, paint)
            }
        }

        if (position >= 0) {
            val x = left + position.toFloat() / duration * w
            paint.color = palette.head
            paint.strokeWidth = 2f * unit
            c.drawLine(x, top, x, bottom, paint)
        }
    }

    /** Recorrido del clip (sin mapa de fondo): inicio en verde, golpes en rojo y [at] (hora) marcado. */
    fun drawRoute(
        c: Canvas, area: RectF, track: TrackLog.Track?, at: Long, palette: Palette, unit: Float, emptyText: String,
        stillText: String = emptyText,
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val pts = track?.points ?: emptyList()
        if (pts.size < 2) {
            paint.color = palette.text
            paint.textSize = 11f * unit
            paint.textAlign = Paint.Align.CENTER
            c.drawText(emptyText, area.centerX(), area.centerY(), paint)
            return
        }
        // Casi sin moverse (parado o el GPS oscilando): un punto y un aviso, en vez de un garabato
        if (track!!.distanceM < STILL_METERS) {
            paint.color = palette.start
            c.drawCircle(area.centerX(), area.centerY() - 10f * unit, 7f * unit, paint)
            paint.color = palette.text
            paint.textSize = 11f * unit
            paint.textAlign = Paint.Align.CENTER
            c.drawText(stillText, area.centerX(), area.centerY() + 18f * unit, paint)
            return
        }
        // Proyección sencilla: vale de sobra para unos cientos de metros
        val lat0 = Math.toRadians(pts.map { it.lat }.average())
        val kx = cos(lat0)
        val xs = pts.map { it.lon * kx }
        val ys = pts.map { it.lat }
        var minX = xs.min()
        var maxX = xs.max()
        var minY = ys.min()
        var maxY = ys.max()
        // Parado: un recorrido mínimo de ~50 m para que no se dispare el zoom
        val minSpan = 0.0005
        if (maxX - minX < minSpan) {
            val m = (maxX + minX) / 2; minX = m - minSpan / 2; maxX = m + minSpan / 2
        }
        if (maxY - minY < minSpan) {
            val m = (maxY + minY) / 2; minY = m - minSpan / 2; maxY = m + minSpan / 2
        }
        val pad = 14f * unit
        val w = area.width() - 2 * pad
        val h = area.height() - 2 * pad
        val scale = min(w / (maxX - minX), h / (maxY - minY))
        val offX = area.left + pad + (w - (maxX - minX) * scale).toFloat() / 2f
        val offY = area.top + pad + (h - (maxY - minY) * scale).toFloat() / 2f
        fun px(p: TrackLog.Point) = (offX + (p.lon * kx - minX) * scale).toFloat()
        fun py(p: TrackLog.Point) = (offY + (maxY - p.lat) * scale).toFloat()

        val path = Path()
        pts.forEachIndexed { i, p -> if (i == 0) path.moveTo(px(p), py(p)) else path.lineTo(px(p), py(p)) }
        paint.style = Paint.Style.STROKE
        paint.color = palette.line
        paint.strokeWidth = 3.5f * unit
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeCap = Paint.Cap.ROUND
        c.drawPath(path, paint)
        paint.style = Paint.Style.FILL

        // Inicio (verde) y final (blanco) del clip
        paint.color = palette.start
        c.drawCircle(px(pts.first()), py(pts.first()), 6f * unit, paint)
        paint.color = palette.head
        c.drawCircle(px(pts.last()), py(pts.last()), 5f * unit, paint)

        track?.let { t ->
            t.impacts.forEach { g ->
                t.pointAt(g.time)?.let { p ->
                    paint.color = palette.impact
                    c.drawCircle(px(p), py(p), 6f * unit, paint)
                }
            }
        }

        if (at > 0) {
            track?.pointAt(at)?.let { p ->
                if (abs(p.time - at) < 10_000L) {
                    // Momento que se está viendo: punto grande del color de la línea con borde blanco
                    paint.color = palette.head
                    c.drawCircle(px(p), py(p), 9f * unit, paint)
                    paint.color = palette.line
                    c.drawCircle(px(p), py(p), 6.5f * unit, paint)
                }
            }
        }
    }
}

/** Gráfica de velocidad del reproductor. Tocarla o arrastrar mueve el vídeo. */
class SpeedGraphView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : View(context, attrs) {

    var onSeek: ((Long) -> Unit)? = null
    private var track: TrackLog.Track? = null
    private var clipStart = 0L
    private var duration = 0L
    private var position = -1L
    private val area = RectF()
    private val emptyText = context.getString(R.string.player_no_speed)

    fun setData(track: TrackLog.Track?, clipStart: Long) {
        this.track = track
        this.clipStart = clipStart
        invalidate()
    }

    fun update(positionMs: Long, durationMs: Long) {
        position = positionMs
        if (durationMs > 0) duration = durationMs
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        area.set(0f, 0f, width.toFloat(), height.toFloat())
        Charts.drawSpeed(canvas, area, track, clipStart, duration, position, Charts.DARK, resources.displayMetrics.density, emptyText)
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (duration <= 0) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val frac = (event.x / width).coerceIn(0f, 1f)
                onSeek?.invoke((frac * duration).toLong())
            }
        }
        return true
    }
}

/** Recorrido del clip en el reproductor, con la posición del momento que se está viendo. */
class RouteView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var track: TrackLog.Track? = null
    private var at = 0L
    private val area = RectF()
    private val emptyText = context.getString(R.string.player_no_route)
    private val stillText = context.getString(R.string.player_route_still)

    fun setData(track: TrackLog.Track?) {
        this.track = track
        invalidate()
    }

    fun update(time: Long) {
        at = time
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        area.set(0f, 0f, width.toFloat(), height.toFloat())
        Charts.drawRoute(canvas, area, track, at, Charts.DARK, resources.displayMetrics.density, emptyText, stillText)
    }
}
