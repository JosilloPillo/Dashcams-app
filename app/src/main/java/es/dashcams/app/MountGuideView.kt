package es.dashcams.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.AttributeSet
import android.view.Surface
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/**
 * Guía de montaje: encima de la imagen de la cámara dibuja dónde debería quedar el horizonte
 * (a un tercio de arriba: ⅓ de cielo y ⅔ de carretera) y, con el acelerómetro, dónde está ahora y
 * si el móvil está torcido. Todo en verde cuando está bien colocado.
 */
class MountGuideView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : View(context, attrs), SensorEventListener {

    /**
     * Recibe la inclinación (grados), cuánto mira hacia abajo la cámara (grados), si está derecho
     * y si el horizonte cae en la franja verde.
     */
    var onAngles: ((roll: Float, pitchDown: Float, rollOk: Boolean, horizonOk: Boolean) -> Unit)? = null

    /** Campo de visión vertical de lo que se ve en pantalla (grados); lo calcula la cámara. */
    var vfov = 50f
        set(value) {
            field = value.coerceIn(25f, 120f)
            invalidate()
        }

    private val manager = context.getSystemService(SensorManager::class.java)
    private val sensor: Sensor? = manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gravity = FloatArray(3)
    private var hasGravity = false
    private var roll = 0f
    private var pitchDown = 0f

    private val density = resources.displayMetrics.density
    private val green = ContextCompat.getColor(context, R.color.verde_ok)
    private val red = ContextCompat.getColor(context, R.color.rojo_rec)

    private val thin = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66FFFFFF
        strokeWidth = 1.2f * density
    }
    private val band = Paint().apply { color = 0x4022A447 }
    private val dashed = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = 2.5f * density
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(14f * density, 9f * density), 0f)
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 4f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 15f * density
        typeface = ResourcesCompat.getFont(context, R.font.public_sans_semibold)
        setShadowLayer(4f * density, 0f, 1f * density, 0x99000000.toInt())
    }

    /** Dónde cae el horizonte, de 0 (arriba) a 1 (abajo de la pantalla). */
    private val horizonFraction: Float
        get() {
            val tanHalf = tan(Math.toRadians(vfov / 2.0)).toFloat()
            return 0.5f - tan(Math.toRadians(pitchDown.toDouble())).toFloat() / tanHalf * 0.5f
        }

    val rollOk: Boolean get() = abs(roll) <= ROLL_OK
    val horizonOk: Boolean get() = horizonFraction in BAND_TOP..BAND_BOTTOM

    /** Bien colocado: derecho y con el horizonte en la franja verde (un tercio de cielo, más o menos). */
    val isLevel: Boolean get() = rollOk && horizonOk

    fun start() {
        hasGravity = false
        sensor?.let { manager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
    }

    fun stop() {
        manager?.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val v = event.values
        if (!hasGravity) {
            gravity[0] = v[0]; gravity[1] = v[1]; gravity[2] = v[2]
            hasGravity = true
        } else {
            for (i in 0..2) gravity[i] = SMOOTH * gravity[i] + (1 - SMOOTH) * v[i]
        }
        // Del sistema del móvil (en vertical) al de la pantalla tal y como se ve ahora: x a la derecha, y hacia arriba
        val (sx, sy) = when (display?.rotation ?: Surface.ROTATION_90) {
            Surface.ROTATION_90 -> -gravity[1] to gravity[0]
            Surface.ROTATION_270 -> gravity[1] to -gravity[0]
            Surface.ROTATION_180 -> -gravity[0] to -gravity[1]
            else -> gravity[0] to gravity[1]
        }
        val sz = gravity[2]
        roll = Math.toDegrees(atan2(sx.toDouble(), sy.toDouble())).toFloat()
        // Pantalla hacia arriba (z > 0) = la cámara de atrás mira hacia abajo
        pitchDown = Math.toDegrees(atan2(sz.toDouble(), sy.toDouble())).toFloat()
        onAngles?.invoke(roll, pitchDown, rollOk, horizonOk)
        invalidate()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val target = h / 3f
        val pad = 16f * density

        // Tercios verticales
        canvas.drawLine(w / 3f, 0f, w / 3f, h, thin)
        canvas.drawLine(2 * w / 3f, 0f, 2 * w / 3f, h, thin)
        // Franja buena para el horizonte y su línea de puntos
        canvas.drawRect(0f, h * BAND_TOP, w, h * BAND_BOTTOM, band)
        canvas.drawLine(0f, target, w, target, dashed)
        canvas.drawLine(0f, 2 * h / 3f, w, 2 * h / 3f, thin)

        canvas.drawText(context.getString(R.string.guide_sky), pad, h * BAND_TOP - 10f * density, label)
        canvas.drawText(context.getString(R.string.guide_horizon), pad, target + 6f * density - label.ascent() / 2, label)
        canvas.drawText(context.getString(R.string.guide_road), pad, 2 * h / 3f - 10f * density, label)
        label.textAlign = Paint.Align.RIGHT
        canvas.drawText(context.getString(R.string.guide_hood), w - pad, h - 76f * density, label)
        label.textAlign = Paint.Align.LEFT

        if (!hasGravity) return
        // Horizonte estimado: sube si la cámara mira hacia abajo y se gira con la inclinación
        val y = (horizonFraction * h).coerceIn(-h, 2 * h)
        // Si el móvil gira a la izquierda, el paisaje se ve girado a la derecha
        val angle = Math.toRadians(roll.toDouble())
        val len = w * 0.22f
        val dx = (cos(angle) * len).toFloat()
        val dy = (sin(angle) * len).toFloat()
        line.color = if (isLevel) green else red
        canvas.drawLine(w / 2f - dx, y - dy, w / 2f + dx, y + dy, line)
        canvas.drawCircle(w / 2f, y, 7f * density, line)
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    companion object {
        const val ROLL_OK = 1.5f
        /** Franja buena para el horizonte: alrededor de ⅓ desde arriba, con margen. */
        private const val BAND_TOP = 0.24f
        private const val BAND_BOTTOM = 0.44f
        private const val SMOOTH = 0.85f
    }
}
