package es.dashcams.app

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Detector de golpes con el acelerómetro del móvil, como el sensor G de las dashcams.
 *
 * Se separa la gravedad (filtro lento) del movimiento. En un choque el tirón es sobre todo
 * horizontal (hacia delante, atrás o los lados); los baches dan tirones verticales. Por eso cuenta
 * la parte horizontal, y la vertical solo si es mucho más fuerte, para no guardar cada bache.
 *
 * Solo funciona mientras se graba. Si salta, se guarda el clip igual que con GUARDAR.
 */
class ImpactSensor(context: Context, private val onImpact: (g: Float) -> Unit) : SensorEventListener {

    /** Sensibilidad: fuerza horizontal (en g) a partir de la que se considera un golpe. */
    enum class Level(val threshold: Float) {
        OFF(Float.MAX_VALUE),
        LOW(3.0f),
        MEDIUM(2.0f),
        HIGH(1.3f);

        companion object {
            fun fromName(name: String?): Level = values().firstOrNull { it.name == name } ?: MEDIUM
        }
    }

    private val manager = context.getSystemService(SensorManager::class.java)
    private val sensor: Sensor? = manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    val isAvailable: Boolean get() = sensor != null

    var level: Level = Level.MEDIUM

    /** Hace falta el sensor: para detectar golpes o para enseñar la fuerza G en el vídeo. */
    val isWanted: Boolean get() = level != Level.OFF || Telemetry.showGForce

    var isRunning = false
        private set

    private val gravity = FloatArray(3)
    private var gravityReady = false
    private var startedAt = 0L
    private var lastImpact = 0L

    fun start() {
        if (isRunning || sensor == null || !isWanted) return
        gravityReady = false
        startedAt = SystemClock.elapsedRealtime()
        isRunning = manager?.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME) == true
    }

    fun stop() {
        if (!isRunning) return
        try {
            manager?.unregisterListener(this)
        } catch (e: Exception) {
        }
        isRunning = false
        Telemetry.gForce = 0f
    }

    override fun onSensorChanged(event: SensorEvent) {
        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        if (!gravityReady) {
            gravity[0] = x
            gravity[1] = y
            gravity[2] = z
            gravityReady = true
            return
        }
        // La gravedad cambia despacio (filtro paso bajo); lo que queda es el movimiento
        gravity[0] = ALPHA * gravity[0] + (1 - ALPHA) * x
        gravity[1] = ALPHA * gravity[1] + (1 - ALPHA) * y
        gravity[2] = ALPHA * gravity[2] + (1 - ALPHA) * z
        val gx = gravity[0]
        val gy = gravity[1]
        val gz = gravity[2]
        val gNorm = sqrt(gx * gx + gy * gy + gz * gz)
        if (gNorm < 1f) return

        val lx = x - gx
        val ly = y - gy
        val lz = z - gz
        val total2 = lx * lx + ly * ly + lz * lz
        val vertical = (lx * gx + ly * gy + lz * gz) / gNorm
        val horizontalG = sqrt(max(0f, total2 - vertical * vertical)) / SensorManager.GRAVITY_EARTH
        val totalG = sqrt(total2) / SensorManager.GRAVITY_EARTH

        val now = SystemClock.elapsedRealtime()
        // Los primeros segundos el filtro aún se está ajustando a cómo está colocado el móvil
        if (now - startedAt < WARMUP_MS) return

        // Para el vídeo: el pico se mantiene y baja poco a poco, para que se pueda leer
        Telemetry.gForce = max(horizontalG, Telemetry.gForce * DISPLAY_DECAY)

        if (level == Level.OFF) return
        val threshold = level.threshold
        if (horizontalG >= threshold || totalG >= threshold * VERTICAL_FACTOR) {
            if (now - lastImpact < COOLDOWN_MS) return
            lastImpact = now
            val g = max(horizontalG, totalG)
            Telemetry.impactG = g
            Telemetry.impactAt = System.currentTimeMillis()
            onImpact(g)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    companion object {
        private const val ALPHA = 0.95f
        private const val WARMUP_MS = 3_000L
        /** Tras un golpe no se cuenta otro en 20 s (el mismo choque da varios tirones). */
        private const val COOLDOWN_MS = 20_000L
        /** Un tirón con mucha parte vertical (bache) tiene que ser bastante más fuerte. */
        private const val VERTICAL_FACTOR = 1.6f
        /** Unas 50 lecturas por segundo: el valor que se ve baja a la mitad en ~0,5 s. */
        private const val DISPLAY_DECAY = 0.973f
    }
}
