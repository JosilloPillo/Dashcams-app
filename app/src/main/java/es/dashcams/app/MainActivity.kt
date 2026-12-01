package es.dashcams.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.media.AudioAttributes
import android.media.SoundPool
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.graphics.Color
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import es.dashcams.app.databinding.ActivityMainBinding
import es.dashcams.app.databinding.SheetSettingsBinding
import java.util.Locale

class MainActivity : AppCompatActivity(),
    DashcamController.Listener, VoiceCommand.Listener, RecordingService.Controls {

    private lateinit var binding: ActivityMainBinding
    private lateinit var storage: ClipStorage
    private lateinit var dashcam: DashcamController
    private lateinit var voice: VoiceCommand
    private lateinit var location: LocationTracker
    private lateinit var impact: ImpactSensor
    private lateinit var speaker: Speaker

    // Modo conducción
    private var doubleTapOn = true
    private var guardOn = false
    private var guardUnlocked = false

    /** La cámara va ligada a esto y no a la pantalla, para poder seguir grabando en segundo plano. */
    private val cameraLifecycle = CameraLifecycle()

    private val ui = Handler(Looper.getMainLooper())
    private val spanish = Locale.forLanguageTag("es-ES")
    private val prefs by lazy { getSharedPreferences("ajustes", MODE_PRIVATE) }

    /** El usuario estaba grabando cuando la app pasó a segundo plano (con el segundo plano apagado). */
    private var resumeOnStart = false
    /** Paramos nosotros porque el móvil estaba demasiado caliente. */
    private var pausedForHeat = false
    /** El usuario ha pulsado Parar: no volvemos a grabar solos (por ejemplo al cambiar de cámara). */
    private var userStopped = false
    private var cameraStarted = false
    private var serviceRunning = false

    // Ajustes (se guardan en el móvil)
    private var beepOn = true
    private var fitPreview = false
    private var autoDarkOn = false
    private var visible = false
    private val autoDark = Runnable { tryAutoDark() }

    // Aviso de «¿quieres seguir grabando?» cuando parece que has aparcado
    private var wasCharging: Boolean? = null
    private var stoppedSince = 0L
    private var parkAsked = false
    private var parkDialog: androidx.appcompat.app.AlertDialog? = null
    private val parkCheck = object : Runnable {
        override fun run() {
            checkParked()
            ui.postDelayed(this, PARK_CHECK_MS)
        }
    }
    private var voiceOn = false
    private var keepInBackground = true
    /** Se ha abierto otra pantalla de la propia app (Clips): no hay que parar de grabar. */
    private var inAppScreen = false
    /** La pantalla ha estado tapada (Clips, otra app…): al volver se revisan las dos cámaras. */
    private var wasStopped = false
    /** Al salir, Android no dejó seguir grabando en segundo plano: se avisa al volver. */
    private var backgroundFailed = false
    private var bubbleOn = false

    private var batteryTemp = -1f
    private var batteryLevel = -1
    private var charging = false

    /** Ajustes abiertos (para refrescarlos si cambian permisos o la descarga de la voz). */
    private var settings: SheetSettingsBinding? = null
    private var settingsHost: SettingsActivity? = null

    private val soundPool: SoundPool = SoundPool.Builder()
        .setMaxStreams(1)
        .setAudioAttributes(
            AudioAttributes.Builder()
                // Como alarma: suena aunque el móvil esté en silencio o con el volumen de sistema a cero,
                // que es como suelen ir en el coche. Antes no se oía en muchos móviles.
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        )
        .build()
    private var beepId = 0

    private val requestPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onPermissionsResult() }

    /** Tras pedir permisos (desde aquí o desde la pantalla de Ajustes). */
    fun onPermissionsResult() {
        run {
            if (hasCameraPermission()) {
                startCameraOnce()
            } else {
                binding.statusText.setText(R.string.need_camera)
            }
            if ((dashcam.soundOn || voiceOn) && !hasAudioPermission()) {
                Toast.makeText(
                    this,
                    getString(R.string.toast_no_mic),
                    Toast.LENGTH_LONG
                ).show()
            } else if (dashcam.soundOn && dashcam.isLoopRunning) {
                Toast.makeText(this, getString(R.string.toast_sound_next), Toast.LENGTH_SHORT).show()
            }
            if (wantsLocation() && !location.hasPermission()) {
                Toast.makeText(
                    this,
                    getString(R.string.toast_no_location),
                    Toast.LENGTH_LONG
                ).show()
            }
            settings?.let { refreshSettings(it) }
            syncVoice()
            syncLocation()
        }
    }

    /** Pide permisos desde la pantalla que esté a la vista (Ajustes o esta). */
    private fun askPermissions(permissions: Array<String>) {
        val host = settingsHost
        if (host != null && !host.isFinishing) host.askPermissions(permissions)
        else requestPermissions.launch(permissions)
    }

    /** Contexto para diálogos y pantallas del sistema: el de Ajustes si está abierta. */
    private fun ui(): Context = settingsHost?.takeIf { !it.isFinishing } ?: this

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            batteryTemp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -10) / 10f
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            batteryLevel = if (level >= 0 && scale > 0) level * 100 / scale else -1
            charging = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            // Se ha quitado el cargador grabando: lo normal es que hayas apagado el coche
            if (wasCharging == true && !charging && dashcam.isLoopRunning && !parkAsked) {
                askParked(getString(R.string.park_reason_charger))
            }
            wasCharging = charging
            checkHeat()
            // Con la batería a punto de agotarse se cierra el vídeo a tiempo: si el móvil se apaga
            // con el vídeo abierto, ese minuto no se puede reproducir.
            if (!charging && batteryLevel in 0..2 && dashcam.isLoopRunning) {
                dashcam.stopLoop()
                Toast.makeText(context, getString(R.string.toast_battery_low), Toast.LENGTH_LONG).show()
                speaker.say(getString(R.string.say_battery))
            }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            binding.previewView.display?.let { dashcam.updateRotation(it.rotation) }
        }
    }

    /** Cada segundo: pantalla, voz, GPS y servicio de segundo plano al día. Sigue en segundo plano. */
    private val tick = object : Runnable {
        override fun run() {
            updateStatus()
            syncVoice()
            syncLocation()
            syncImpact()
            syncBackgroundService()
            ui.postDelayed(this, 1_000L)
        }
    }

    private val resetSaveButton = Runnable { binding.btnSave.setText(R.string.save) }

    /**
     * Punto rojo del REC: se enciende y apaga cada medio segundo. Antes iba con el reloj de 1 s de
     * la pantalla y, al coincidir los tiempos, se quedaba fijo (encendido o apagado).
     */
    private var blinking = false
    private val blink = object : Runnable {
        override fun run() {
            if (!blinking) return
            binding.recDot.visibility = if (binding.recDot.visibility == View.VISIBLE) View.INVISIBLE else View.VISIBLE
            ui.postDelayed(this, 500L)
        }
    }


    private val hideSavedChip = Runnable {
        binding.savedChip.animate()
            .alpha(0f)
            .translationY(-12f * resources.displayMetrics.density)
            .setDuration(250)
            .withEndAction { binding.savedChip.visibility = View.GONE }
            .start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // La primera vez, antes de pedir permisos, la bienvenida explica qué se va a pedir y por qué.
        if (!WelcomeActivity.seen(this)) {
            startActivity(Intent(this, WelcomeActivity::class.java))
            finish()
            return
        }
        CrashLog.install(this)
        Reports.init(this)
        instance = this
        // El botón flotante sale al dejar la app desde cualquier pantalla (no solo desde esta)
        AppVisibility.install(application)
        AppVisibility.listener = { shown ->
            if (shown) FloatingButton.hide(this)
            else if (bubbleOn && keepInBackground && sessionActive() && RecordingService.isForeground) {
                FloatingButton.show(this)
            }
        }
        Telemetry.searchingText = getString(R.string.overlay_gps_searching)
        Telemetry.impactLabel = getString(R.string.overlay_impact)
        CrashLog.beforeCrash = { if (::dashcam.isInitialized) dashcam.stopLoop() }
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        showLastCrash()
        // Justo después de la bienvenida no hace falta el banner
        if (savedInstanceState == null && !intent.getBooleanExtra("desde_bienvenida", false)) showPromo()
        roundInsidePreview()
        setupInsideDrag()

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()
        keepControlsAwayFromNotch()

        storage = ClipStorage(this)
        dashcam = DashcamController(this, cameraLifecycle, storage, this)
        voice = VoiceCommand(this, this)
        location = LocationTracker(this)
        impact = ImpactSensor(this) { g -> onImpact(g) }
        impact.level = ImpactSensor.Level.fromName(prefs.getString(KEY_IMPACT, null))
        speaker = Speaker(this)
        speaker.enabled = prefs.getBoolean(KEY_SPEAK, false)
        doubleTapOn = prefs.getBoolean(KEY_DOUBLE_TAP, true)
        guardOn = prefs.getBoolean(KEY_GUARD, false)
        // Sin «empezar al abrir», es como si se hubiera parado a mano: se graba al pulsar el botón
        if (!prefs.getBoolean(KEY_AUTOSTART, true)) userStopped = true

        dashcam.soundOn = prefs.getBoolean(KEY_SOUND, true) // sonido activado por defecto
        dashcam.setInitialCamera(savedCameraMode())
        beepOn = prefs.getBoolean(KEY_BEEP, true)
        fitPreview = prefs.getBoolean(KEY_FIT, false)
        autoDarkOn = prefs.getBoolean(KEY_AUTO_DARK, false) // apagado de serie
        voiceOn = prefs.getBoolean(KEY_VOICE, false)
        voice.phraseText = currentPhrase()
        keepInBackground = prefs.getBoolean(KEY_BACKGROUND, true)
        bubbleOn = prefs.getBoolean(KEY_BUBBLE, false) // apagado de serie: al activarlo se piden los permisos
        Telemetry.showSpeed = prefs.getBoolean(KEY_OVERLAY_SPEED, true)
        Telemetry.showCoords = prefs.getBoolean(KEY_OVERLAY_COORDS, true)
        Telemetry.showGForce = prefs.getBoolean(KEY_OVERLAY_G, false)
        dashcam.nightMode = prefs.getBoolean(KEY_NIGHT, false)
        dashcam.focusInfinity = prefs.getBoolean(KEY_FOCUS, false)
        applyPreviewScale()
        beepId = soundPool.load(this, R.raw.guardado, 1)

        // Marca y entrada de los elementos como en los vídeos: kicker bajando, botones con rebote
        binding.brandText.text = Brand.wordmark()
        Brand.enter(binding.kicker, delayMs = 50, fromDp = -12f, durationMs = 400)
        Brand.pop(binding.btnSave, delayMs = 250)

        binding.btnSave.setOnClickListener { saveEvent() }
        binding.btnStartStop.setOnClickListener { toggleRecording() }
        binding.btnSettings.setOnClickListener { openSettings() }
        setupMountGuide()
        binding.btnClips.setOnClickListener {
            // Ir a Clips no para la grabación: sigue siendo la app.
            inAppScreen = true
            startActivity(Intent(this, GalleryActivity::class.java))
        }
        binding.btnDark.setOnClickListener { setDarkMode(true) }
        setupTouchGestures()
        applyGuard()
        ui.postDelayed(parkCheck, PARK_CHECK_MS)

        // Temperatura y reloj interno: funcionan también con la app en segundo plano
        ContextCompat.registerReceiver(
            this,
            batteryReceiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        ui.post(tick)
        RecordingService.controls = this

        val missing = buildList {
            if (!hasCameraPermission()) add(Manifest.permission.CAMERA)
            if ((dashcam.soundOn || voiceOn) && !hasAudioPermission()) add(Manifest.permission.RECORD_AUDIO)
            if (wantsLocation() && !location.hasPermission()) {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
                add(Manifest.permission.ACCESS_COARSE_LOCATION)
            }
            // Android 13+: sin este permiso no sale la notificación con «Guardar clip»
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (hasCameraPermission()) startCameraOnce()
        if (missing.isNotEmpty()) requestPermissions.launch(missing.toTypedArray())
    }

    private fun startCameraOnce() {
        if (cameraStarted || !hasCameraPermission()) return
        cameraStarted = true
        cameraLifecycle.resume()
        dashcam.startCamera()
    }

    override fun onStart() {
        super.onStart()
        inAppScreen = false
        visible = true
        RecordingService.cancelParkedAsk(this)
        FloatingButton.hide(this)
        if (backgroundFailed) {
            backgroundFailed = false
            Toast.makeText(
                this,
                RecordingService.lastError?.let { getString(R.string.toast_background_failed_reason, it) }
                    ?: getString(R.string.toast_background_failed),
                Toast.LENGTH_LONG
            ).show()
        }
        settings?.let { refreshSettings(it) } // p. ej. al volver de dar el permiso del botón flotante
        if (cameraStarted) cameraLifecycle.resume()
        dashcam.attachPreview(binding.previewView, binding.insidePreview)
        if (cameraStarted && wasStopped) dashcam.reopenIfBoth()
        watchPreview()
        wasStopped = false
        getSystemService(DisplayManager::class.java)?.registerDisplayListener(displayListener, ui)

        if (resumeOnStart && dashcam.isCameraReady && !pausedForHeat) {
            resumeOnStart = false
            dashcam.startLoop()
        }
        syncBackgroundService()
        restartAutoDark()
    }

    override fun onStop() {
        hideMountGuide()
        wasStopped = true
        visible = false
        ui.removeCallbacks(autoDark)
        getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(displayListener)
        dashcam.detachPreview()

        val inBackgroundOk = keepInBackground && sessionActive() && RecordingService.isForeground
        if (inAppScreen && sessionActive()) {
            // Se ha abierto Clips: la app sigue a la vista, se sigue grabando.
        } else if (inBackgroundOk) {
            // Sigue grabando con la app en segundo plano (hay notificación fija y, si se quiere, botón flotante).
            if (bubbleOn) FloatingButton.show(this)
        } else {
            if (keepInBackground && sessionActive()) backgroundFailed = true
            // Sin segundo plano: paramos y, al volver, seguimos grabando solos.
            if (dashcam.isLoopRunning) resumeOnStart = true
            dashcam.stopLoop()
            voice.stop()
            location.stop()
            cameraLifecycle.pause()
            stopBackgroundService()
        }
        super.onStop()
    }

    override fun onDestroy() {
        // Se ha ido directa a la bienvenida sin montar nada
        if (!::binding.isInitialized) {
            super.onDestroy()
            return
        }
        // Salir de la app (botón Atrás o cerrarla): se para todo.
        ui.removeCallbacksAndMessages(null)
        try {
            unregisterReceiver(batteryReceiver)
        } catch (e: Exception) {
        }
        if (RecordingService.controls === this) RecordingService.controls = null
        if (instance === this) {
            instance = null
            AppVisibility.listener = null
        }
        FloatingButton.hide(this)
        dashcam.release()
        voice.release()
        location.stop()
        impact.stop()
        speaker.release()
        cameraLifecycle.destroy()
        stopBackgroundService()
        soundPool.release()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    /** Hay una sesión de grabación en marcha (grabando o en pausa por calor). */
    private fun sessionActive(): Boolean = dashcam.isLoopRunning || pausedForHeat

    // ---- Servicio de segundo plano ----

    private fun syncBackgroundService() {
        val wanted = keepInBackground && cameraLifecycle.isActive && sessionActive()
        if (wanted && !serviceRunning) {
            // Android solo deja arrancarlo con la app a la vista
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                try {
                    RecordingService.start(this)
                    serviceRunning = true
                } catch (e: Exception) {
                    serviceRunning = false
                }
            }
        } else if (!wanted && serviceRunning) {
            stopBackgroundService()
        }
    }

    private fun stopBackgroundService() {
        if (!serviceRunning) return
        RecordingService.stop(this)
        serviceRunning = false
    }

    /** Botón "Guardar clip" de la notificación. */
    override fun onSaveRequested() {
        saveEvent()
    }

    override fun onShutdownRequested() {
        // Se cierra el vídeo que se está grabando para que lo grabado hasta ahora se pueda ver.
        ui.post { if (dashcam.isLoopRunning) dashcam.stopLoop() }
    }

    // ---- DashcamController.Listener ----

    override fun onCameraReady() {
        Reports.key("modo_camara", dashcam.cameraMode.name)
        Reports.key("dos_camaras_activas", dashcam.bothActive.toString())
        dashcam.bothProblem?.let { Reports.key("dos_camaras_problema", it.take(200)) }
        // Como una dashcam de verdad: en cuanto la cámara está lista, empieza a grabar.
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || serviceRunning) {
            if (!pausedForHeat && !userStopped) dashcam.startLoop()
        } else if (!userStopped) {
            resumeOnStart = true
        }
        watchPreview()
        // El servicio de segundo plano se arranca ya, con la app a la vista (luego Android no deja)
        syncBackgroundService()
        settings?.let { refreshSettings(it) }
        updateStatus()
    }

    override fun onDashcamError(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        updateStatus()
    }

    override fun onDashcamInfo(message: String) {
        Toast.makeText(this, message, if (message.length > 60) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    }

    // ---- VoiceCommand.Listener ----

    override fun onStopRequested() {
        ui.post {
            parkDialog?.dismiss()
            if (dashcam.isLoopRunning) toggleRecording()
        }
    }

    override fun onVoiceCommand() {
        // Si la pantalla estaba en negro, vuelve para que se vea que se ha guardado
        if (binding.darkOverlay.isVisible) setDarkMode(false)
        saveEvent()
        restartAutoDark()
    }

    /** Cualquier toque en la pantalla vuelve a contar los 30 s desde cero. */
    override fun onUserInteraction() {
        super.onUserInteraction()
        restartAutoDark()
        if (guardUnlocked) {
            ui.removeCallbacks(relockGuard)
            ui.postDelayed(relockGuard, GUARD_RELOCK_MS)
        }
    }

    // ---- Modo conducción: doble toque, protección contra toques ----

    /**
     * Detector de toques: [single] para un toque suelto, doble toque guarda (si está activado),
     * [long] para mantener pulsado.
     */
    private fun tapDetector(single: () -> Unit, long: (() -> Unit)? = null) =
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: android.view.MotionEvent): Boolean = true
            override fun onSingleTapUp(e: android.view.MotionEvent): Boolean {
                if (!doubleTapOn) single()
                return true
            }
            override fun onSingleTapConfirmed(e: android.view.MotionEvent): Boolean {
                if (doubleTapOn) single()
                return true
            }
            override fun onDoubleTap(e: android.view.MotionEvent): Boolean {
                if (doubleTapOn) doubleTapSave() else single()
                return true
            }
            override fun onLongPress(e: android.view.MotionEvent) {
                long?.invoke()
            }
        })

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun setupTouchGestures() {
        // Imagen de la cámara: doble toque en cualquier sitio guarda
        val preview = tapDetector(single = {})
        binding.previewView.setOnTouchListener { _, e -> preview.onTouchEvent(e); true }
        // Pantalla en negro: un toque la quita; doble toque guarda sin encenderla
        val dark = tapDetector(single = { setDarkMode(false) })
        binding.darkOverlay.setOnTouchListener { _, e -> dark.onTouchEvent(e); true }
        // Protección: un toque solo avisa; doble toque guarda; mantener pulsado desbloquea
        val guard = tapDetector(single = { guardHint() }, long = { unlockGuard() })
        binding.guardLayer.setOnTouchListener { _, e -> guard.onTouchEvent(e); true }
    }

    private fun doubleTapSave() {
        saveEvent()
        restartAutoDark()
    }

    /** Enseña u oculta la capa que tapa los botones según los ajustes. */
    private fun applyGuard() {
        binding.guardLayer.isVisible = guardOn && !guardUnlocked
        binding.guardText.setText(R.string.guard_locked)
        if (!guardOn) {
            guardUnlocked = false
            ui.removeCallbacks(relockGuard)
        }
    }

    private fun guardHint() {
        binding.guardText.setText(if (doubleTapOn) R.string.guard_hint else R.string.guard_hint_no_double)
        Brand.bump(binding.guardPill)
        ui.removeCallbacks(resetGuardText)
        ui.postDelayed(resetGuardText, 3_000L)
    }

    private val resetGuardText = Runnable { binding.guardText.setText(R.string.guard_locked) }

    private fun unlockGuard() {
        guardUnlocked = true
        applyGuard()
        Toast.makeText(this, R.string.guard_unlocked, Toast.LENGTH_SHORT).show()
        ui.removeCallbacks(relockGuard)
        ui.postDelayed(relockGuard, GUARD_RELOCK_MS)
    }

    /** Se vuelve a bloquear sola tras un rato sin tocar la pantalla. */
    private val relockGuard = Runnable {
        if (guardOn && guardUnlocked) {
            guardUnlocked = false
            applyGuard()
        }
    }

    override fun onVoiceState(listening: Boolean, message: String?) {
        if (message != null) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        settings?.let { refreshSettings(it) }
        updateStatus()
    }

    /** La voz solo escucha mientras se graba, con permiso de micrófono y si está activada. */
    private fun syncVoice() {
        if (!::voice.isInitialized) return
        val shouldListen = voiceOn && voice.isModelReady && hasAudioPermission() &&
            dashcam.isLoopRunning && cameraLifecycle.isActive
        if (shouldListen) voice.start() else if (voice.isListening) voice.stop()
    }

    // ---- Imagen en negro ----

    /**
     * A veces, al volver de otra pantalla, la imagen de la cámara se queda en negro aunque se siga
     * grabando. Se comprueba a los 3 s: si no llega imagen, se vuelve a conectar la vista; si sigue
     * en negro, se reabre la cámara (lo mismo que cambiar de cámara y volver, con un corte de 1-2 s).
     */
    private var previewRetries = 0
    private var lastPreviewRestart = 0L
    private val previewWatch = Runnable { checkPreview() }

    private fun watchPreview() {
        previewRetries = 0
        ui.removeCallbacks(previewWatch)
        ui.postDelayed(previewWatch, PREVIEW_CHECK_MS)
    }

    private fun checkPreview() {
        if (!visible || binding.darkOverlay.isVisible || !::dashcam.isInitialized || !dashcam.isCameraReady) return
        if (binding.previewView.previewStreamState.value == PreviewView.StreamState.STREAMING) return
        previewRetries++
        when (previewRetries) {
            1 -> {
                dashcam.detachPreview()
                dashcam.attachPreview(binding.previewView, binding.insidePreview)
                ui.postDelayed(previewWatch, PREVIEW_CHECK_MS)
            }
            2 -> {
                // Como mucho una vez por minuto, para no quedarse reabriendo en bucle si no se arregla
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastPreviewRestart < 60_000L) return
                lastPreviewRestart = now
                Reports.problem("Imagen en negro", "se reabre la cámara (modo ${dashcam.cameraMode.name})")
                dashcam.restartCamera()
            }
        }
    }

    // ---- Golpes ----

    /** El detector de golpes solo funciona mientras se graba. */
    private fun syncImpact() {
        if (!::impact.isInitialized) return
        if (dashcam.isLoopRunning && impact.isWanted) impact.start() else impact.stop()
    }

    private fun onImpact(g: Float) {
        if (!dashcam.isLoopRunning) return
        TrackLog.addImpact(g)
        Reports.key("ultimo_golpe_g", String.format(Locale.US, "%.1f", g))
        saveEvent(impactG = g)
    }

    // ---- GPS ----

    private fun wantsLocation(): Boolean = Telemetry.showSpeed || Telemetry.showCoords

    /** El GPS solo funciona si hace falta para el vídeo y la cámara está abierta. */
    private fun syncLocation() {
        if (!::location.isInitialized) return
        val wanted = wantsLocation() && location.hasPermission() && cameraLifecycle.isActive && cameraStarted
        if (wanted) location.start() else location.stop()
    }

    // ---- Botón GUARDAR, teclas de volumen y mandos Bluetooth ----

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // Las teclas de volumen y los mandos Bluetooth de selfie (que envían "subir volumen")
        // guardan el clip: así no hace falta tocar la pantalla.
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            keyCode == KeyEvent.KEYCODE_HEADSETHOOK ||
            keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
            keyCode == KeyEvent.KEYCODE_CAMERA
        ) {
            if (event.repeatCount == 0) saveEvent()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    /** [impactG]: lo ha guardado el detector de golpes (fuerza en g). */
    private fun saveEvent(impactG: Float? = null) {
        if (dashcam.saveEvent()) {
            // Aviso hablado si está activado; si no (o la voz aún no está lista), el pitido
            val said = speaker.say(getString(if (impactG != null) R.string.say_impact else R.string.say_saved))
            if (!said && beepOn && beepId != 0) soundPool.play(beepId, 1f, 1f, 1, 0, 1f)
            if (impactG != null) {
                binding.savedChipTitle.setText(R.string.impact_chip_title)
                binding.savedChipText.text = getString(
                    R.string.impact_chip_text,
                    String.format(Locale.getDefault(), "%.1f", impactG)
                )
            } else {
                binding.savedChipTitle.setText(R.string.saved_chip_title)
                binding.savedChipText.setText(R.string.saved_chip_text)
            }

            binding.btnSave.setText(R.string.saved)
            Brand.bump(binding.btnSave)
            ui.removeCallbacks(resetSaveButton)
            ui.postDelayed(resetSaveButton, 2_500L)

            // Chip blanco con check verde que entra con rebote y se va solo
            ui.removeCallbacks(hideSavedChip)
            binding.savedChip.animate().cancel()
            binding.savedChip.translationY = 0f
            binding.savedChip.visibility = View.VISIBLE
            Brand.pop(binding.savedChip, fromRightDp = 40f)
            ui.postDelayed(hideSavedChip, 2_200L)
        } else {
            Toast.makeText(this, R.string.not_recording, Toast.LENGTH_SHORT).show()
        }
        updateStatus()
    }

    /** Estado de grabación de la última vez que se pintó la pantalla (null: aún no se sabe). */
    private var lastRecording: Boolean? = null
    private var recAnimator: android.animation.ValueAnimator? = null

    /** El botón de grabar se abre hacia la derecha con «Grabando» o «Parado» y vuelve a cerrarse. */
    private fun announceRecording(recording: Boolean) {
        val pill = binding.btnStartStop
        val label = binding.recLabel
        val dp = resources.displayMetrics.density
        val closed = (48 * dp).toInt()
        ui.removeCallbacks(closeRecPill)
        recAnimator?.cancel()
        label.setText(if (recording) R.string.rec_pill_on else R.string.rec_pill_off)
        label.visibility = View.VISIBLE
        label.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val open = pill.paddingStart + binding.recIcon.layoutParams.width +
            (label.layoutParams as LinearLayout.LayoutParams).marginStart + label.measuredWidth
        animatePillWidth(pill.layoutParams.width.coerceAtLeast(closed), open) {
            ui.postDelayed(closeRecPill, REC_PILL_MS)
        }
    }

    private val closeRecPill = Runnable {
        val closed = (48 * resources.displayMetrics.density).toInt()
        animatePillWidth(binding.btnStartStop.layoutParams.width, closed) {
            binding.recLabel.visibility = View.GONE
        }
    }

    private fun animatePillWidth(from: Int, to: Int, end: () -> Unit) {
        val pill = binding.btnStartStop
        recAnimator = android.animation.ValueAnimator.ofInt(from, to).apply {
            duration = 260L
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener {
                pill.layoutParams.width = it.animatedValue as Int
                pill.requestLayout()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(animation: android.animation.Animator) { if (!cancelled) end() }
            })
            start()
        }
    }

    private fun toggleRecording() {
        if (dashcam.isLoopRunning) {
            pausedForHeat = false
            userStopped = true
            dashcam.stopLoop(report = true)
            speaker.say(getString(R.string.say_stopped))
        } else if (batteryTemp >= HEAT_STOP_C) {
            Toast.makeText(this, getString(R.string.toast_too_hot), Toast.LENGTH_LONG).show()
        } else {
            pausedForHeat = false
            userStopped = false
            dashcam.startLoop()
            speaker.say(getString(R.string.say_started))
        }
        syncVoice()
        syncImpact()
        syncBackgroundService()
        updateStatus()
    }

    // ---- Ajustes ----

    /** Ajustes se abre en su propia pantalla, en vertical (como Clips). La grabación sigue. */
    private fun openSettings() {
        inAppScreen = true
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    /** Ajustes ya no está a la vista. */
    fun unbindSettings(host: SettingsActivity) {
        if (settingsHost !== host) return
        settingsHost = null
        settings = null
    }

    /** La pantalla de Ajustes está a la vista otra vez (p. ej. al volver de un permiso del sistema). */
    fun refreshSettingsScreen() {
        settings?.let { refreshSettings(it) }
    }

    /** Monta los ajustes en la pantalla de Ajustes: el estado y la lógica siguen aquí. */
    fun bindSettings(host: SettingsActivity, s: SheetSettingsBinding) {
        settings = s
        settingsHost = host

        s.title.text = Brand.highlight(getString(R.string.settings), getString(R.string.settings))
        refreshSettings(s)
        buildIconRow(s)

        s.switchSound.setOnCheckedChangeListener { _, on ->
            if (on == (dashcam.soundOn && hasAudioPermission())) return@setOnCheckedChangeListener
            dashcam.soundOn = on
            prefs.edit().putBoolean(KEY_SOUND, on).apply()
            if (on && !hasAudioPermission()) {
                askPermissions(arrayOf(Manifest.permission.RECORD_AUDIO))
            }
            refreshSettings(s)
        }
        s.switchBeep.setOnCheckedChangeListener { _, on ->
            beepOn = on
            prefs.edit().putBoolean(KEY_BEEP, on).apply()
            if (on && beepId != 0) soundPool.play(beepId, 1f, 1f, 1, 0, 1f) // para que se oiga cómo suena
        }
        s.switchAutoDark.setOnCheckedChangeListener { _, on ->
            autoDarkOn = on
            prefs.edit().putBoolean(KEY_AUTO_DARK, on).apply()
            restartAutoDark()
        }
        s.rowMountGuide.setOnClickListener {
            showMountGuide()
            host.finish()
        }
        s.switchNight.setOnCheckedChangeListener { _, on ->
            if (on == dashcam.nightMode) return@setOnCheckedChangeListener
            dashcam.nightMode = on
            prefs.edit().putBoolean(KEY_NIGHT, on).apply()
        }
        s.switchFocus.setOnCheckedChangeListener { _, on ->
            if (on == dashcam.focusInfinity) return@setOnCheckedChangeListener
            dashcam.focusInfinity = on
            prefs.edit().putBoolean(KEY_FOCUS, on).apply()
        }
        s.switchFit.setOnCheckedChangeListener { _, on ->
            fitPreview = on
            prefs.edit().putBoolean(KEY_FIT, on).apply()
            applyPreviewScale()
        }

        // Datos en el vídeo (la fecha y la hora no se pueden quitar)
        s.switchSpeed.setOnCheckedChangeListener { _, on ->
            Telemetry.showSpeed = on
            prefs.edit().putBoolean(KEY_OVERLAY_SPEED, on).apply()
            askLocationIfNeeded()
            refreshSettings(s)
        }
        s.switchCoords.setOnCheckedChangeListener { _, on ->
            Telemetry.showCoords = on
            prefs.edit().putBoolean(KEY_OVERLAY_COORDS, on).apply()
            askLocationIfNeeded()
            refreshSettings(s)
        }
        s.switchGForce.setOnCheckedChangeListener { _, on ->
            if (on == Telemetry.showGForce) return@setOnCheckedChangeListener
            Telemetry.showGForce = on
            prefs.edit().putBoolean(KEY_OVERLAY_G, on).apply()
            syncImpact()
            refreshSettings(s)
        }

        // Segundo plano
        s.switchBackground.setOnCheckedChangeListener { _, on ->
            keepInBackground = on
            prefs.edit().putBoolean(KEY_BACKGROUND, on).apply()
            syncBackgroundService()
            refreshSettings(s)
        }
        s.rowBattery.setOnClickListener { openBatterySettings() }
        s.rowLimit.setOnClickListener { chooseLoopLimit(s) }
        s.switchAutoStart.setOnCheckedChangeListener { _, on ->
            prefs.edit().putBoolean(KEY_AUTOSTART, on).apply()
        }
        s.switchReports.setOnCheckedChangeListener { _, on ->
            if (on != Reports.isOn(this)) Reports.set(this, on)
        }
        // Oculto: mantener pulsado manda un informe de prueba (para comprobar que llegan)
        s.rowPrivacy.setOnLongClickListener {
            if (Reports.isOn(this)) {
                Reports.problem("Prueba", "informe de prueba enviado desde Ajustes")
                Reports.flush()
                Toast.makeText(this, getString(R.string.toast_test_report), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, getString(R.string.toast_enable_reports_first), Toast.LENGTH_SHORT).show()
            }
            true
        }
        s.rowPrivacy.setOnClickListener {
            try {
                ui().startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Reports.PRIVACY_URL)))
            } catch (ignored: Exception) {
            }
        }
        s.rowLanguage.setOnClickListener { chooseLanguage(s) }
        s.rowWeb.setOnClickListener { openUrl("https://dashcams.es") }
        s.rowContact.setOnClickListener { contact() }
        s.rowRate.setOnClickListener { rateApp() }
        s.rowShare.setOnClickListener { shareApp() }
        s.versionValue.text = BuildConfig.VERSION_NAME
        s.rowWelcome.setOnClickListener {
            inAppScreen = true // es una pantalla de la propia app: ni parar ni sacar el botón flotante
            ui().startActivity(Intent(this, WelcomeActivity::class.java))
        }
        s.switchBubble.setOnCheckedChangeListener { _, on ->
            bubbleOn = on
            prefs.edit().putBoolean(KEY_BUBBLE, on).apply()
            if (on && !FloatingButton.canShow(this)) openOverlaySettings()
            refreshSettings(s)
        }
        s.bubbleNote.setOnClickListener {
            if (bubbleOn && !FloatingButton.canShow(this)) openOverlaySettings()
        }

        for ((view, mode) in listOf(
            s.camRoad to DashcamController.CameraMode.ROAD,
            s.camInside to DashcamController.CameraMode.INSIDE,
            s.camBoth to DashcamController.CameraMode.BOTH,
        )) {
            view.setOnClickListener {
                if (mode == dashcam.cameraMode || !view.isEnabled) return@setOnClickListener
                Brand.bump(view)
                val filmsInside = mode != DashcamController.CameraMode.ROAD
                if (filmsInside && !prefs.getBoolean(KEY_INSIDE_WARNED, false)) {
                    MaterialAlertDialogBuilder(ui())
                        .setTitle(R.string.inside_title)
                        .setMessage(R.string.inside_text)
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.inside_ok) { _, _ ->
                            prefs.edit().putBoolean(KEY_INSIDE_WARNED, true).apply()
                            switchCamera(mode)
                            refreshSettings(s)
                        }
                        .show()
                } else {
                    switchCamera(mode)
                    refreshSettings(s)
                }
            }
        }
        val segments = listOf(
            s.impactOff to ImpactSensor.Level.OFF,
            s.impactLow to ImpactSensor.Level.LOW,
            s.impactMedium to ImpactSensor.Level.MEDIUM,
            s.impactHigh to ImpactSensor.Level.HIGH,
        )
        for ((view, level) in segments) {
            view.setOnClickListener {
                if (!impact.isAvailable || level == impact.level) return@setOnClickListener
                impact.level = level
                prefs.edit().putString(KEY_IMPACT, level.name).apply()
            syncImpact()
                refreshSettings(s)
                Brand.bump(view)
            }
        }
        // Conducción
        s.switchDoubleTap.setOnCheckedChangeListener { _, on ->
            doubleTapOn = on
            prefs.edit().putBoolean(KEY_DOUBLE_TAP, on).apply()
        }
        s.switchGuard.setOnCheckedChangeListener { _, on ->
            if (on == guardOn) return@setOnCheckedChangeListener
            guardOn = on
            guardUnlocked = false
            prefs.edit().putBoolean(KEY_GUARD, on).apply()
            applyGuard()
        }
        s.switchSpeak.setOnCheckedChangeListener { _, on ->
            if (on == speaker.enabled) return@setOnCheckedChangeListener
            speaker.enabled = on
            prefs.edit().putBoolean(KEY_SPEAK, on).apply()
            // Para oír cómo suena (la voz tarda un momento en cargarse la primera vez)
            if (on) ui.postDelayed({ speaker.say(getString(R.string.say_saved)) }, 900L)
        }
        s.switchVoice.setOnCheckedChangeListener { _, on ->
            if (on == voiceOn) return@setOnCheckedChangeListener
            setVoice(on)
        }
        s.phraseGroup.setOnCheckedChangeListener { _, checkedId ->
            if (checkedId == phraseRadioId() || checkedId == R.id.phraseCustom) return@setOnCheckedChangeListener
            val chosen = when (checkedId) {
                R.id.phraseRed -> VoiceCommand.Phrase.CODIGO_ROJO
                R.id.phraseAlert -> VoiceCommand.Phrase.ALERTA
                else -> VoiceCommand.Phrase.EMERGENCIA
            }
            prefs.edit().putString(KEY_PHRASE, chosen.name).apply()
            voice.phraseText = chosen.text // si estaba escuchando, se reinicia con la nueva frase
            refreshSettings(s)
            syncVoice()
        }
        // Frase propia: se escribe en un cuadro (también para cambiarla si ya estaba elegida)
        s.phraseCustom.setOnClickListener { askCustomPhrase(s) }
        s.rowTestPhrase.setOnClickListener { testPhrase() }
    }

    // ---- Frase de voz ----

    /** Frase con la que se guarda: la propia si se ha elegido y escrito, o una de las de serie. */
    private fun currentPhrase(): String {
        val custom = prefs.getString(KEY_CUSTOM_PHRASE, null)
        if (prefs.getString(KEY_PHRASE, null) == PHRASE_CUSTOM && !custom.isNullOrBlank()) return custom
        return VoiceCommand.Phrase.fromName(prefs.getString(KEY_PHRASE, null)).text
    }

    private fun phraseRadioId(): Int {
        val custom = prefs.getString(KEY_CUSTOM_PHRASE, null)
        if (prefs.getString(KEY_PHRASE, null) == PHRASE_CUSTOM && !custom.isNullOrBlank()) return R.id.phraseCustom
        return when (VoiceCommand.Phrase.fromName(prefs.getString(KEY_PHRASE, null))) {
            VoiceCommand.Phrase.CODIGO_ROJO -> R.id.phraseRed
            VoiceCommand.Phrase.ALERTA -> R.id.phraseAlert
            VoiceCommand.Phrase.EMERGENCIA -> R.id.phraseEmergency
        }
    }

    /** Palabras tan corrientes que, solas, harían saltar la voz en cualquier conversación. */
    private val commonWords = setOf(
        "hola", "vale", "si", "no", "que", "de", "la", "el", "los", "las", "un", "una", "y", "o", "a", "en",
        "por", "para", "con", "pues", "bueno", "ya", "eh", "ok", "okey", "venga", "mira", "oye", "guarda",
        "guardar", "graba", "grabar", "esto", "eso", "aqui", "ahi", "mas", "muy", "bien", "mal", "todo",
        "nada", "va", "vamos", "me", "te", "se", "lo", "le", "es", "esta", "estoy", "hay", "yo", "tu"
    )

    private fun askCustomPhrase(s: SheetSettingsBinding) {
        val ctx = ui()
        val dp = resources.displayMetrics.density
        val input = android.widget.EditText(ctx).apply {
            setText(prefs.getString(KEY_CUSTOM_PHRASE, ""))
            setSelection(text.length)
            hint = getString(R.string.phrase_custom_hint)
            isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val box = android.widget.FrameLayout(ctx).apply {
            setPadding((24 * dp).toInt(), (8 * dp).toInt(), (24 * dp).toInt(), 0)
            addView(input)
        }
        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.phrase_custom_title)
            .setMessage(R.string.phrase_custom_text)
            .setView(box)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.phrase_custom_save, null)
            .setOnDismissListener { refreshSettings(s) }
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val phrase = voice.cleanPhrase(input.text.toString())
                val error = phraseProblem(phrase)
                if (error != null) {
                    input.error = error
                    return@setOnClickListener
                }
                prefs.edit().putString(KEY_PHRASE, PHRASE_CUSTOM).putString(KEY_CUSTOM_PHRASE, phrase).apply()
                voice.phraseText = phrase
                syncVoice()
                dialog.dismiss()
                Toast.makeText(this, getString(R.string.phrase_custom_saved, phrase), Toast.LENGTH_LONG).show()
            }
        }
        dialog.show()
    }

    /** Qué le pasa a una frase propia, o null si vale. */
    private fun phraseProblem(phrase: String): String? {
        val words = phrase.split(' ').filter { it.isNotBlank() }
        if (words.size < 2) return getString(R.string.phrase_err_short)
        if (words.size > 4) return getString(R.string.phrase_err_long)
        val plain = words.map {
            java.text.Normalizer.normalize(it, java.text.Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
        }
        if (plain.all { it in commonWords }) return getString(R.string.phrase_err_common)
        val unknown = voice.unknownWords(phrase)
        if (!unknown.isNullOrEmpty()) return getString(R.string.phrase_err_unknown, unknown.joinToString(", "))
        return null
    }

    /** Escucha unos segundos y dice si ha entendido la frase, para probarla antes de conducir. */
    private fun testPhrase() {
        if (!voice.isModelReady) {
            Toast.makeText(this, R.string.voice_test_no_model, Toast.LENGTH_LONG).show()
            return
        }
        if (!hasAudioPermission()) {
            askPermissions(arrayOf(Manifest.permission.RECORD_AUDIO))
            return
        }
        val phrase = voice.phraseText
        val listening = MaterialAlertDialogBuilder(ui())
            .setTitle(R.string.voice_test)
            .setMessage(getString(R.string.voice_test_say, phrase))
            .setCancelable(false)
            .show()
        voice.listenOnce(6) { heard ->
            listening.dismiss()
            val message = when {
                heard == null -> getString(R.string.voice_test_nothing)
                voice.matches(heard, phrase) -> getString(R.string.voice_test_ok, heard)
                else -> getString(R.string.voice_test_wrong, heard)
            }
            MaterialAlertDialogBuilder(ui())
                .setTitle(R.string.voice_test)
                .setMessage(message)
                .setPositiveButton(R.string.close, null)
                .show()
            settings?.let { refreshSettings(it) }
        }
    }

    /** Pone los interruptores y textos de la hoja según el estado actual. */
    private fun refreshSettings(s: SheetSettingsBinding) {
        val micOk = hasAudioPermission()
        s.switchSound.isChecked = dashcam.soundOn && micOk
        s.soundNote.text = when {
            !micOk -> getString(R.string.sound_note_no_mic)
            dashcam.soundOn -> getString(R.string.sound_note_on)
            else -> getString(R.string.sound_note_off)
        }
        s.switchBeep.isChecked = beepOn
        s.switchFit.isChecked = fitPreview
        s.switchNight.isChecked = dashcam.nightMode
        s.nightNote.text = getString(R.string.night_note)
        val canFocus = dashcam.canFixFocus()
        s.switchFocus.isChecked = dashcam.focusInfinity && canFocus
        s.switchFocus.isEnabled = canFocus
        s.focusNote.text = getString(if (canFocus) R.string.focus_note else R.string.focus_note_unsupported)
        Help.setAlert(s.focusNote, !canFocus)
        s.switchAutoDark.isChecked = autoDarkOn
        s.switchReports.isChecked = Reports.isOn(this)
        s.languageValue.text = currentLanguageName()
        s.switchAutoStart.isChecked = prefs.getBoolean(KEY_AUTOSTART, true)

        // Datos en el vídeo
        s.switchSpeed.isChecked = Telemetry.showSpeed
        s.switchCoords.isChecked = Telemetry.showCoords
        s.switchGForce.isChecked = Telemetry.showGForce
        s.overlayNote.text = if (dashcam.isCameraReady && !dashcam.overlayActive) {
            getString(R.string.overlay_note_unsupported)
        } else {
            getString(R.string.overlay_note)
        }
        s.locationNote.text = when {
            !wantsLocation() -> getString(R.string.location_note_off)
            !location.hasPermission() -> getString(R.string.location_note_no_permission)
            !Telemetry.hasFix -> getString(R.string.location_note_searching)
            else -> getString(R.string.location_note_ok)
        }

        // Segundo plano
        s.switchBackground.isChecked = keepInBackground
        val power = getSystemService(PowerManager::class.java)
        val unrestricted = power?.isIgnoringBatteryOptimizations(packageName) == true
        s.backgroundNote.text = when {
            !keepInBackground -> getString(R.string.background_note_off)
            unrestricted -> getString(R.string.background_note_ok)
            else -> getString(R.string.background_note_restricted)
        }
        RecordingService.lastError?.let { err ->
            if (keepInBackground) s.backgroundNote.append("\n" + getString(R.string.background_last_error, err))
        }
        val store = ClipStorage(this)
        val gbText = { b: Long -> String.format(java.util.Locale("es", "ES"), "%.1f", b / ClipStorage.GB.toDouble()) }
        val limitGb = store.loopLimitGb()
        s.limitValue.text = getString(R.string.limit_value, limitGb)
        s.limitNote.text = getString(
            R.string.limit_note, gbText(store.loopUsedBytes()), gbText(store.freeBytes()), limitGb * 7
        )
        s.switchBubble.isChecked = bubbleOn
        s.switchBubble.isEnabled = keepInBackground
        s.bubbleNote.text = when {
            !keepInBackground -> getString(R.string.bubble_note_needs_background)
            !bubbleOn -> getString(R.string.bubble_note_off)
            !FloatingButton.canShow(this) -> getString(R.string.bubble_note_no_permission)
            else -> getString(R.string.bubble_note_on)
        }
        s.rowBattery.isVisible = !unrestricted

        val bothPossible = dashcam.supportsBothCameras || dashcam.cameraMode == DashcamController.CameraMode.BOTH
        s.camBoth.isEnabled = bothPossible
        s.camBoth.alpha = if (bothPossible) 1f else 0.4f
        paintSegments(
            listOf(
                s.camRoad to (dashcam.cameraMode == DashcamController.CameraMode.ROAD),
                s.camInside to (dashcam.cameraMode == DashcamController.CameraMode.INSIDE),
                s.camBoth to (dashcam.cameraMode == DashcamController.CameraMode.BOTH),
            )
        )
        s.bothNote.text = when {
            dashcam.bothActive ->
                getString(R.string.both_note_active)
            dashcam.cameraMode == DashcamController.CameraMode.BOTH ->
                getString(R.string.both_note_failed) +
                    (dashcam.bothProblem?.let { "\n" + getString(R.string.both_note_reason, it) } ?: "")
            dashcam.supportsBothCameras ->
                getString(R.string.both_note_supported)
            else -> getString(R.string.both_note_unsupported)
        }

        // Tramo elegido: pastilla blanca con texto azul marino; los demás, transparentes
        val navy = ContextCompat.getColor(this, R.color.azul_marino)
        listOf(
            s.impactOff to ImpactSensor.Level.OFF,
            s.impactLow to ImpactSensor.Level.LOW,
            s.impactMedium to ImpactSensor.Level.MEDIUM,
            s.impactHigh to ImpactSensor.Level.HIGH,
        ).forEach { (view, level) ->
            val chosen = level == impact.level
            view.setBackgroundResource(if (chosen) R.drawable.bg_tab_selected else R.drawable.bg_row)
            view.setTextColor(if (chosen) navy else Color.WHITE)
            view.isSelected = chosen
        }
        s.impactSegments.alpha = if (impact.isAvailable) 1f else 0.4f
        s.impactNote.text = when {
            !impact.isAvailable -> getString(R.string.impact_note_none)
            impact.level == ImpactSensor.Level.OFF -> getString(R.string.impact_note_off)
            impact.level == ImpactSensor.Level.LOW -> getString(R.string.impact_low) + ". " + getString(R.string.impact_note_on)
            impact.level == ImpactSensor.Level.HIGH -> getString(R.string.impact_high) + ". " + getString(R.string.impact_note_on)
            else -> getString(R.string.impact_medium) + ". " + getString(R.string.impact_note_on)
        }

        s.switchDoubleTap.isChecked = doubleTapOn
        s.switchGuard.isChecked = guardOn
        s.switchSpeak.isChecked = speaker.enabled

        s.switchVoice.isChecked = voiceOn
        s.phraseGroup.check(phraseRadioId())
        val custom = prefs.getString(KEY_CUSTOM_PHRASE, null)
        s.phraseCustom.text = if (phraseRadioId() == R.id.phraseCustom && !custom.isNullOrBlank()) {
            getString(R.string.phrase_custom_set, custom)
        } else {
            getString(R.string.phrase_custom)
        }
        s.rowTestPhrase.isVisible = voice.isModelReady
        s.voiceProgress.isVisible = voice.isDownloading
        s.voiceNote.text = when {
            voice.isDownloading -> getString(R.string.voice_note_downloading)
            !voiceOn -> getString(R.string.voice_note_off)
            !micOk -> getString(R.string.voice_note_no_mic)
            voice.failed -> getString(R.string.voice_note_failed)
            !voice.isModelReady -> getString(R.string.voice_note_no_model)
            voice.isListening -> getString(R.string.voice_note_listening, "«" + voice.phraseText + "»")
            else -> getString(R.string.voice_note_idle)
        }

        // Avisos que se ven aunque la ayuda («?») esté plegada
        Help.setAlert(s.soundNote, dashcam.soundOn && !micOk)
        Help.setAlert(s.overlayNote, dashcam.isCameraReady && !dashcam.overlayActive)
        Help.setAlert(s.locationNote, wantsLocation() && !location.hasPermission())
        Help.setAlert(s.backgroundNote, keepInBackground && (!unrestricted || RecordingService.lastError != null))
        Help.setAlert(s.bubbleNote, keepInBackground && bubbleOn && !FloatingButton.canShow(this))
        Help.setAlert(s.bothNote, dashcam.cameraMode == DashcamController.CameraMode.BOTH && !dashcam.bothActive)
        Help.setAlert(s.impactNote, !impact.isAvailable)
        Help.setAlert(
            s.voiceNote,
            voiceOn && (voice.isDownloading || !micOk || voice.failed || !voice.isModelReady)
        )
    }

    private fun askLocationIfNeeded() {
        if (wantsLocation() && !location.hasPermission()) {
            askPermissions(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
        }
        syncLocation()
    }

    /** Abre la lista de optimización de batería del móvil; si no existe, la guía de dontkillmyapp.com. */
    /**
     * Banner de Dashcams España al abrir la app: uno distinto cada vez. La grabación empieza igual
     * debajo; se cierra con la X, tocándolo (abre el enlace) o solo a los 10 segundos.
     */
    private fun showPromo() {
        val promo = Promos.next(this)
        val box = binding.promo
        val dp = resources.displayMetrics.density
        box.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, 18 * dp)
            }
        }
        box.clipToOutline = true
        // Grande: hasta el 88 % del ancho o el 78 % del alto (sale solo al abrir, puede tapar los botones) de la pantalla (lo que llegue antes)
        val dm = resources.displayMetrics
        val byWidth = (dm.widthPixels * 0.88f).toInt()
        val byHeight = (dm.heightPixels * 0.78f * 960 / 504).toInt()
        val w = minOf(byWidth, byHeight, (900 * dp).toInt())
        val lp = binding.promoImage.layoutParams
        lp.width = w
        lp.height = w * 504 / 960
        binding.promoImage.layoutParams = lp
        binding.promoImage.setImageResource(promo.image)
        binding.promoCta.setText(promo.cta)
        val hide = Runnable { hidePromo() }
        val open = View.OnClickListener {
            hidePromo()
            if (promo.url == null) {
                inAppScreen = true
                startActivity(Intent(this, GalleryActivity::class.java))
                Toast.makeText(this, getString(R.string.toast_pick_clip), Toast.LENGTH_LONG).show()
            } else {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(promo.url)))
                } catch (e: Exception) {
                }
            }
        }
        binding.promoImage.setOnClickListener(open)
        binding.promoCta.setOnClickListener(open)
        binding.promoClose.setOnClickListener { hidePromo() }
        box.alpha = 0f
        box.scaleX = 0.92f
        box.scaleY = 0.92f
        box.isVisible = true
        box.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(600).setDuration(280)
            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        ui.postDelayed(hide, Promos.SHOW_MS)
    }

    private fun hidePromo() {
        val box = binding.promo
        if (!box.isVisible) return
        box.animate().alpha(0f).scaleX(0.95f).scaleY(0.95f).setStartDelay(0).setDuration(180)
            .withEndAction { box.isVisible = false }.start()
    }

    /** La imagen del interior con las esquinas redondeadas, igual que su marco amarillo. */
    private fun roundInsidePreview() {
        val dp = resources.displayMetrics.density
        fun round(view: View, radius: Float) {
            view.outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, v.width, v.height, radius)
                }
            }
            view.clipToOutline = true
        }
        round(binding.insideFrame, 10 * dp)
        round(binding.insidePreview, 8 * dp)
    }

    /**
     * La ventanita del interior se arrastra con el dedo y, al soltarla, se coloca en la esquina más
     * cercana. Se recuerda la esquina elegida.
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun setupInsideDrag() {
        val frame = binding.insideFrame
        placeInside(prefs.getInt(KEY_INSIDE_CORNER, 1), animate = false)
        var downX = 0f
        var downY = 0f
        frame.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX - v.translationX
                    downY = e.rawY - v.translationY
                    v.animate().scaleX(1.05f).scaleY(1.05f).setDuration(80).start()
                }
                MotionEvent.ACTION_MOVE -> {
                    v.translationX = e.rawX - downX
                    v.translationY = e.rawY - downY
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val parent = v.parent as View
                    val cx = v.x + v.width / 2f
                    val cy = v.y + v.height / 2f
                    val right = cx > parent.width / 2f
                    val bottom = cy > parent.height / 2f
                    val corner = (if (bottom) 2 else 0) + (if (right) 1 else 0)
                    prefs.edit().putInt(KEY_INSIDE_CORNER, corner).apply()
                    placeInside(corner, animate = true)
                }
            }
            true
        }
    }

    /** 0 arriba izquierda · 1 arriba derecha · 2 abajo izquierda · 3 abajo derecha. */
    private fun placeInside(corner: Int, animate: Boolean) {
        val frame = binding.insideFrame
        val dp = resources.displayMetrics.density
        val oldX = frame.x
        val oldY = frame.y
        val lp = frame.layoutParams as android.widget.FrameLayout.LayoutParams
        val bottom = corner >= 2
        val right = corner % 2 == 1
        lp.gravity = (if (bottom) Gravity.BOTTOM else Gravity.TOP) or (if (right) Gravity.END else Gravity.START)
        // Lejos de la barra de arriba y de los botones de abajo
        lp.topMargin = if (bottom) 0 else (64 * dp).toInt()
        lp.bottomMargin = if (bottom) (112 * dp).toInt() else 0
        lp.marginStart = (16 * dp).toInt()
        lp.marginEnd = (16 * dp).toInt()
        frame.layoutParams = lp
        frame.translationX = 0f
        frame.translationY = 0f
        if (!animate) {
            frame.scaleX = 1f
            frame.scaleY = 1f
            return
        }
        // Que se deslice desde donde se soltó hasta la esquina
        frame.post {
            frame.translationX = oldX - frame.x
            frame.translationY = oldY - frame.y
            frame.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f)
                .setDuration(220).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        }
    }

    /** Cuánto puede ocupar la grabación normal antes de que se borren los minutos más viejos. */
    private fun chooseLoopLimit(s: SheetSettingsBinding) {
        val store = ClipStorage(this)
        // Solo se ofrece lo que cabe: lo ya grabado + lo libre, dejando 2 GB al móvil.
        val room = store.loopUsedBytes() + store.freeBytes() - 2 * ClipStorage.GB
        val options = ClipStorage.LIMIT_OPTIONS.filter { it == 3 || it * ClipStorage.GB <= room }
        val labels = options.map { getString(R.string.limit_option, it, it * 7) }.toTypedArray()
        val current = options.indexOf(store.loopLimitGb()).coerceAtLeast(0)
        MaterialAlertDialogBuilder(ui())
            .setTitle(R.string.limit_title)
            .setSingleChoiceItems(labels, current) { dialog, which ->
                store.setLoopLimitGb(options[which])
                dashcam.trimNow()
                refreshSettings(s)
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Idiomas de la app: código y nombre en su propio idioma ("" = el del móvil). */
    private val languages = listOf("es" to "Castellano", "ca" to "Català", "gl" to "Galego", "eu" to "Euskara")

    private fun currentLanguageName(): String {
        val tag = androidx.appcompat.app.AppCompatDelegate.getApplicationLocales()[0]?.language
        return languages.firstOrNull { it.first == tag }?.second ?: getString(R.string.language_system)
    }

    private fun chooseLanguage(s: SheetSettingsBinding) {
        val tag = androidx.appcompat.app.AppCompatDelegate.getApplicationLocales()[0]?.language
        val names = (listOf(getString(R.string.language_system)) + languages.map { it.second }).toTypedArray()
        val current = languages.indexOfFirst { it.first == tag } + 1
        MaterialAlertDialogBuilder(ui())
            .setTitle(R.string.settings_language)
            .setSingleChoiceItems(names, current) { dialog, which ->
                dialog.dismiss()
                if (which == current) return@setSingleChoiceItems
                val locales = if (which == 0) androidx.core.os.LocaleListCompat.getEmptyLocaleList()
                else androidx.core.os.LocaleListCompat.forLanguageTags(languages[which - 1].first)
                // Se vuelve a la pantalla principal, que se vuelve a crear en el nuevo idioma
                settingsHost?.finish()
                androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(locales)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Si la app se cerró por un fallo la última vez, lo enseña para poder copiarlo y mandarlo. */
    private fun showLastCrash() {
        val text = CrashLog.take(this) ?: return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.crash_title)
            .setMessage(getString(R.string.crash_message) + "\n\n" + text)
            .setPositiveButton(R.string.copy) { _, _ ->
                val cm = getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("Fallo Dashcams España", text))
                Toast.makeText(this, getString(R.string.copied), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.close, null)
            .apply {
                // Quien aún no lo tiene activado puede mandarlo ya (y los siguientes, solos)
                if (!Reports.isOn(this@MainActivity)) {
                    setNeutralButton(R.string.crash_send_auto) { _, _ ->
                        Reports.set(this@MainActivity, true)
                        settings?.let { refreshSettings(it) }
                        Toast.makeText(this@MainActivity, getString(R.string.toast_reports_on), Toast.LENGTH_LONG).show()
                    }
                }
            }
            .show()
    }

    /** Pantalla de Android para dar el permiso "Mostrar sobre otras apps". */
    private fun openOverlaySettings() {
        Toast.makeText(this, getString(R.string.toast_overlay_permission), Toast.LENGTH_LONG).show()
        try {
            ui().startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        } catch (e: Exception) {
            try {
                ui().startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
            } catch (ignored: Exception) {
            }
        }
    }

    private fun openBatterySettings() {
        Toast.makeText(
            this,
            getString(R.string.toast_battery_settings),
            Toast.LENGTH_LONG
        ).show()
        try {
            ui().startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (e: Exception) {
            try {
                ui().startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://dontkillmyapp.com/")))
            } catch (ignored: Exception) {
            }
        }
    }

    private fun setVoice(on: Boolean) {
        voiceOn = on
        prefs.edit().putBoolean(KEY_VOICE, on).apply()
        if (!on) {
            voice.stop()
            settings?.let { refreshSettings(it) }
            updateStatus()
            return
        }
        voice.resetFailure()
        if (!hasAudioPermission()) askPermissions(arrayOf(Manifest.permission.RECORD_AUDIO))
        if (!voice.isModelReady) {
            voice.downloadModel(
                onProgress = { p ->
                    settings?.let {
                        it.voiceProgress.isVisible = true
                        it.voiceProgress.setProgressCompat(p, true)
                        it.voiceNote.text = getString(R.string.voice_note_progress, p)
                    }
                },
                onDone = { ok, error ->
                    if (!ok) {
                        voiceOn = false
                        prefs.edit().putBoolean(KEY_VOICE, false).apply()
                        Toast.makeText(this, error, Toast.LENGTH_LONG).show()
                    }
                    settings?.let { refreshSettings(it) }
                    syncVoice()
                }
            )
        }
        settings?.let { refreshSettings(it) }
        syncVoice()
    }

    private fun switchCamera(mode: DashcamController.CameraMode) {
        prefs.edit()
            .putString(KEY_CAMERA_MODE, mode.name)
            .putBoolean(KEY_INSIDE, mode == DashcamController.CameraMode.INSIDE)
            .apply()
        voice.stop()
        dashcam.switchCamera(mode)
        if (mode != DashcamController.CameraMode.BOTH) {
            Toast.makeText(
                this,
                getString(if (mode == DashcamController.CameraMode.INSIDE) R.string.toast_recording_inside else R.string.toast_recording_road),
                Toast.LENGTH_SHORT
            ).show()
        }
        updateStatus()
    }

    /** Lo elegido en Ajustes. Las versiones anteriores solo guardaban si era el interior. */
    private fun savedCameraMode(): DashcamController.CameraMode {
        val saved = prefs.getString(KEY_CAMERA_MODE, null)
        if (saved != null) return DashcamController.CameraMode.fromName(saved)
        return if (prefs.getBoolean(KEY_INSIDE, false)) DashcamController.CameraMode.INSIDE
        else DashcamController.CameraMode.ROAD
    }

    /** Fila de banderas en Ajustes para elegir el icono de la app. */
    private fun buildIconRow(s: SheetSettingsBinding) {
        val row = s.iconRow
        val ctx = ui()
        row.removeAllViews()
        val dp = resources.displayMetrics.density
        val selected = AppIcons.current(this)
        for (icon in AppIcons.all) {
            val item = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding((8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt(), (6 * dp).toInt())
                minimumWidth = (84 * dp).toInt()
                setBackgroundResource(
                    if (icon.id == selected.id) R.drawable.bg_icon_option_selected else R.drawable.bg_icon_option
                )
                contentDescription = icon.name
                isClickable = true
                isFocusable = true
            }
            item.addView(ImageView(ctx).apply {
                setImageResource(icon.shield)
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
            }, LinearLayout.LayoutParams((44 * dp).toInt(), (52 * dp).toInt()))
            item.addView(TextView(ctx).apply {
                text = icon.name
                setTextColor(Color.WHITE)
                textSize = 12f
                typeface = ResourcesCompat.getFont(this@MainActivity, R.font.public_sans_regular)
                gravity = Gravity.CENTER
                maxLines = 2
                setPadding(0, (4 * dp).toInt(), 0, 0)
            }, LinearLayout.LayoutParams((76 * dp).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT))
            item.setOnClickListener { askIconChange(s, icon) }
            row.addView(item, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (8 * dp).toInt() })
        }
    }

    private fun askIconChange(s: SheetSettingsBinding, icon: AppIcons.Icon) {
        if (icon.id == AppIcons.current(this).id) return
        MaterialAlertDialogBuilder(ui())
            .setTitle(R.string.icon_change_title)
            .setMessage(
                getString(R.string.icon_change_text, icon.name)
            )
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.icon_change_ok) { _, _ ->
                try {
                    AppIcons.apply(this, icon)
                    buildIconRow(s)
                    Toast.makeText(this, getString(R.string.toast_icon_changed, icon.name), Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(this, getString(R.string.toast_icon_failed), Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    /** Selector por tramos: el elegido en pastilla blanca con texto azul marino; los demás, transparentes. */
    private fun paintSegments(items: List<Pair<TextView, Boolean>>) {
        val navy = ContextCompat.getColor(this, R.color.azul_marino)
        for ((view, chosen) in items) {
            view.setBackgroundResource(if (chosen) R.drawable.bg_tab_selected else R.drawable.bg_row)
            view.setTextColor(if (chosen) navy else Color.WHITE)
            view.isSelected = chosen
        }
    }

    private fun openUrl(url: String) {
        try {
            ui().startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (ignored: Exception) {
        }
    }

    /** Correo a Dashcams España con la versión de la app y el móvil ya puestos (ayuda a resolver dudas). */
    private fun contact() {
        val body = "\n\n—\nApp ${BuildConfig.VERSION_NAME} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}"
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:info@dashcams.es"))
            .putExtra(Intent.EXTRA_SUBJECT, getString(R.string.contact_subject))
            .putExtra(Intent.EXTRA_TEXT, body)
        try {
            ui().startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, R.string.contact_no_mail, Toast.LENGTH_LONG).show()
        }
    }

    private fun rateApp() {
        try {
            ui().startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName")))
        } catch (e: Exception) {
            openUrl("https://play.google.com/store/apps/details?id=$packageName")
        }
    }

    private fun shareApp() {
        val text = getString(R.string.share_app_text, "https://play.google.com/store/apps/details?id=$packageName")
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        ui().startActivity(Intent.createChooser(intent, getString(R.string.row_share)))
    }

    private fun applyPreviewScale() {
        binding.previewView.scaleType =
            if (fitPreview) PreviewView.ScaleType.FIT_CENTER else PreviewView.ScaleType.FILL_CENTER
    }

    // ---- Temperatura ----

    private fun checkHeat() {
        if (batteryTemp >= HEAT_STOP_C && dashcam.isLoopRunning) {
            pausedForHeat = true
            dashcam.stopLoop()
            speaker.say(getString(R.string.say_heat))
            Toast.makeText(
                this,
                getString(R.string.toast_heat_stop, String.format(spanish, "%.0f", batteryTemp)),
                Toast.LENGTH_LONG
            ).show()
        } else if (pausedForHeat && batteryTemp in 0f..HEAT_RESUME_C) {
            pausedForHeat = false
            if (dashcam.isCameraReady && !userStopped && cameraLifecycle.isActive) dashcam.startLoop()
            Toast.makeText(this, getString(R.string.toast_heat_resume), Toast.LENGTH_SHORT).show()
            speaker.say(getString(R.string.say_heat_resume))
        }
        updateStatus()
    }

    // ---- Pantalla ----

    private fun updateStatus() {
        if (!::dashcam.isInitialized) return
        binding.insideFrame.isVisible = dashcam.bothActive
        val recording = dashcam.isLoopRunning
        // El punto rojo parpadea con su propio reloj (blink); aquí solo se arranca o se apaga
        if (recording) {
            if (!blinking) {
                blinking = true
                ui.post(blink)
            }
        } else {
            blinking = false
            ui.removeCallbacks(blink)
            binding.recDot.visibility = View.INVISIBLE
        }

        val savedCount = storage.savedClips().size
        val freeGb = storage.freeBytes() / (1024f * 1024f * 1024f)

        // Kicker corto, como en los vídeos: 2-4 palabras
        binding.statusText.text = when {
            pausedForHeat -> getString(R.string.status_heat)
            recording -> {
                val s = dashcam.segmentElapsedMs / 1000L
                val extra = when {
                    freeGb < LOW_SPACE_GB -> getString(R.string.status_low_space)
                    else -> resources.getQuantityString(R.plurals.status_clips, savedCount, savedCount)
                }
                val flags = buildString {
                    if (dashcam.bothActive) append(" · " + getString(R.string.status_flag_both))
                    else if (dashcam.useFrontCamera) append(" · " + getString(R.string.status_flag_inside))
                    if (!dashcam.soundOn || !hasAudioPermission()) append(" · " + getString(R.string.status_flag_no_sound))
                    if (::voice.isInitialized && voice.isListening) append(" · " + getString(R.string.status_flag_voice))
                }
                String.format(spanish, "REC %02d:%02d · %s%s", s / 60, s % 60, extra, flags)
            }
            !dashcam.isCameraReady && !hasCameraPermission() -> getString(R.string.status_no_camera)
            !dashcam.isCameraReady -> getString(R.string.status_starting)
            else -> getString(R.string.status_stopped) + " · " + resources.getQuantityString(R.plurals.status_clips, savedCount, savedCount)
        }

        if (batteryTemp > 0f) {
            binding.tempText.text = String.format(
                spanish,
                "%.0f °C · %d %%%s",
                batteryTemp, batteryLevel, if (charging) " ⚡" else ""
            )
            binding.tempText.setTextColor(
                ContextCompat.getColor(
                    this,
                    when {
                        batteryTemp >= HEAT_STOP_C -> R.color.rojo_rec
                        batteryTemp >= HEAT_WARN_C -> R.color.amarillo
                        else -> android.R.color.white
                    }
                )
            )
        }

        // Grabando: cuadrado blanco (parar); parado: punto rojo (grabar)
        binding.recIcon.setImageResource(if (recording) R.drawable.ic_stop else R.drawable.ic_rec)
        binding.btnStartStop.contentDescription = getString(if (recording) R.string.stop else R.string.record)
        if (lastRecording != null && lastRecording != recording) announceRecording(recording)
        lastRecording = recording
        binding.darkText.text =
            getString(if (recording) R.string.dark_recording else R.string.dark_stopped)
    }

    /**
     * Cada poco se mira si llevas un rato parado (GPS por debajo de 5 km/h). Sin señal GPS
     * no se cuenta. Si vuelves a moverte, el aviso se puede repetir en la siguiente parada.
     */
    private fun checkParked() {
        if (!::dashcam.isInitialized || !dashcam.isLoopRunning) {
            stoppedSince = 0L
            parkAsked = false
            return
        }
        val speed = Telemetry.speedNow()
        val now = android.os.SystemClock.elapsedRealtime()
        when {
            speed < 0f -> Unit
            speed >= MOVING_KMH -> {
                stoppedSince = 0L
                parkAsked = false
            }
            speed >= PARKED_KMH -> Unit // en medio: ni parado ni circulando
            stoppedSince == 0L -> stoppedSince = now
            !parkAsked && now - stoppedSince >= PARK_MS -> askParked(getString(R.string.park_reason_stopped, (PARK_MS / 60_000).toInt()))
        }
    }

    private fun askParked(reason: String) {
        parkAsked = true
        speaker.say(getString(R.string.say_park))
        val title = getString(R.string.park_title)
        val text = getString(R.string.park_text, reason)
        if (visible) {
            if (binding.darkOverlay.isVisible) setDarkMode(false)
            parkDialog?.dismiss()
            parkDialog = MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setMessage(text)
                .setPositiveButton(R.string.park_stop) { _, _ -> if (dashcam.isLoopRunning) toggleRecording() }
                .setNegativeButton(R.string.park_keep, null)
                .setOnDismissListener { parkDialog = null }
                .show()
            if (beepOn && beepId != 0) soundPool.play(beepId, 1f, 1f, 1, 0, 1f)
        } else {
            RecordingService.askParked(this, title, text)
        }
    }

    // ===== Guía de montaje =====

    private var mountStatus: MountGuideView.Status? = null

    private val mountBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = hideMountGuide()
    }

    private fun setupMountGuide() {
        onBackPressedDispatcher.addCallback(this, mountBack)
        binding.mountClose.setOnClickListener { hideMountGuide() }
        binding.mountTips.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.guide_tips_title)
                .setMessage(R.string.guide_tips_text)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
        val green = ContextCompat.getColor(this, R.color.verde_ok)
        val red = ContextCompat.getColor(this, R.color.rojo_rec)
        val es = Locale.forLanguageTag("es-ES")
        binding.mountGuideView.hoodDepression = prefs.getFloat(KEY_HOOD, Float.NaN)
        binding.mountGuideView.onHoodChanged = { prefs.edit().putFloat(KEY_HOOD, it).apply() }
        binding.mountGuideView.onAngles = { roll, pitchDown, rollOk, pitchOk, status ->
            binding.mountRoll.text = getString(R.string.guide_roll, String.format(es, "%.1f", kotlin.math.abs(roll)))
            binding.mountRoll.setTextColor(if (rollOk) green else red)
            binding.mountPitch.text = if (pitchDown >= 0f) {
                getString(R.string.guide_down, String.format(es, "%.0f", pitchDown))
            } else {
                getString(R.string.guide_up, String.format(es, "%.0f", -pitchDown))
            }
            binding.mountPitch.setTextColor(if (pitchOk) green else red)
            if (status != mountStatus) {
                mountStatus = status
                binding.mountHint.setText(
                    when (status) {
                        MountGuideView.Status.OK -> R.string.guide_ok
                        MountGuideView.Status.STRAIGHTEN -> R.string.guide_straighten
                        MountGuideView.Status.TILT_DOWN -> R.string.guide_tilt_down
                        MountGuideView.Status.TILT_UP -> R.string.guide_tilt_up
                        MountGuideView.Status.TOO_LOW -> R.string.guide_too_low
                    }
                )
                if (status == MountGuideView.Status.OK) {
                    binding.mountGuide.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
                }
            }
        }
    }

    /** Abre la guía encima de la imagen de la cámara (los botones se esconden mientras tanto). */
    fun showMountGuide() {
        if (!::binding.isInitialized) return
        setDarkMode(false)
        binding.controls.isVisible = false
        binding.mountGuide.isVisible = true
        binding.mountHint.setText(R.string.guide_hint)
        mountStatus = null
        // Para que la línea caiga donde se ve el horizonte de verdad, según la lente y el zoom
        binding.previewView.post {
            val w = binding.previewView.width.toFloat()
            val h = binding.previewView.height.toFloat()
            if (w > 0 && h > 0) dashcam.verticalFov(w / h, !fitPreview)?.let { binding.mountGuideView.vfov = it }
        }
        binding.mountGuideView.start()
        mountBack.isEnabled = true
    }

    private fun hideMountGuide() {
        if (!::binding.isInitialized || !binding.mountGuide.isVisible) return
        binding.mountGuideView.stop()
        binding.mountGuide.isVisible = false
        binding.controls.isVisible = true
        mountBack.isEnabled = false
        restartAutoDark()
    }

    /** Vuelve a contar el tiempo para apagar la imagen sola (si está activado en Ajustes). */
    private fun restartAutoDark() {
        ui.removeCallbacks(autoDark)
        if (autoDarkOn && visible && !binding.darkOverlay.isVisible) {
            ui.postDelayed(autoDark, AUTO_DARK_MS)
        }
    }

    private fun tryAutoDark() {
        if (!autoDarkOn || !visible || binding.darkOverlay.isVisible) return
        // Con Ajustes o el banner abiertos no se apaga: se vuelve a mirar en un rato
        if (settings != null || binding.promo.isVisible || binding.mountGuide.isVisible) {
            restartAutoDark()
            return
        }
        setDarkMode(true)
    }

    /** Tapa la pantalla de negro y baja el brillo al mínimo: el móvil se calienta menos. */
    private fun setDarkMode(on: Boolean) {
        if (binding.darkOverlay.isVisible == on) return
        binding.darkOverlay.isVisible = on
        // Con una sola cámara se deja de pintar la imagen (menos trabajo, menos calor); la grabación sigue.
        // Con las dos a la vez no se toca: al volver a ponerla se quedaría en negro.
        if (::dashcam.isInitialized && !dashcam.bothActive) {
            if (on) dashcam.detachPreview()
            else dashcam.attachPreview(binding.previewView, binding.insidePreview)
        }
        if (!on) {
            restartAutoDark()
            watchPreview()
        }
        val params = window.attributes
        params.screenBrightness =
            if (on) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = params
        updateStatus()
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    /**
     * Separa los controles del agujero de la cámara frontal, pero solo si de verdad molesta:
     * en horizontal suele quedar a media altura de un lado, donde no hay botones. Y el margen
     * es el mismo a los dos lados, para que el kicker y GUARDAR queden en el centro de la pantalla.
     */
    private fun keepControlsAwayFromNotch() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.controls) { view, insets ->
            val cutout = insets.displayCutout
            val w = view.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            val h = view.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
            var side = 0
            cutout?.boundingRects?.forEach { r ->
                // Arriba (marca, kicker, temperatura) o abajo (botones): ahí sí hay que apartarse
                val inBars = r.top < h * BAR_ZONE || r.bottom > h * (1 - BAR_ZONE)
                if (!inBars) return@forEach
                side = maxOf(side, if (r.centerX() < w / 2) r.right else w - r.left)
            }
            val bars = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            view.updatePadding(left = side, top = bars.top, right = side, bottom = bars.bottom)
            insets
        }
    }

    private fun hasCameraPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    private fun hasAudioPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    companion object {
        private const val KEY_SOUND = "sonido"
        /** Franja de arriba y de abajo (en proporción de la altura) donde están los controles. */
        private const val BAR_ZONE = 0.28f
        /** Cuánto se queda abierto el botón de grabar con «Grabando» / «Parado». */
        private const val REC_PILL_MS = 1_800L
        private const val PREVIEW_CHECK_MS = 3_000L
        private const val KEY_BEEP = "pitido"
        private const val KEY_FIT = "encuadre_completo"
        private const val KEY_AUTO_DARK = "pantalla_negra_auto"
        private const val AUTO_DARK_MS = 30_000L
        private const val PARK_CHECK_MS = 20_000L
        private const val PARK_MS = 5 * 60_000L
        private const val PARKED_KMH = 5f
        private const val MOVING_KMH = 15f
        private const val KEY_INSIDE = "camara_interior"
        private const val KEY_CAMERA_MODE = "modo_camara"
        private const val KEY_INSIDE_WARNED = "aviso_interior_visto"
        private const val KEY_VOICE = "voz"
        private const val KEY_PHRASE = "frase_voz"
        private const val KEY_CUSTOM_PHRASE = "frase_voz_propia"
        private const val PHRASE_CUSTOM = "PROPIA"
        private const val KEY_IMPACT = "golpe_sensibilidad"
        private const val KEY_AUTOSTART = "empezar_al_abrir"
        private const val KEY_DOUBLE_TAP = "doble_toque"
        private const val KEY_GUARD = "proteccion_toques"
        private const val KEY_SPEAK = "avisos_hablados"
        private const val GUARD_RELOCK_MS = 20_000L
        private const val KEY_BACKGROUND = "segundo_plano"
        private const val KEY_BUBBLE = "boton_flotante"
        private const val KEY_INSIDE_CORNER = "esquina_interior"
        private const val KEY_OVERLAY_SPEED = "datos_velocidad"
        private const val KEY_OVERLAY_COORDS = "datos_coordenadas"
        private const val KEY_OVERLAY_G = "datos_fuerza_g"
        private const val KEY_NIGHT = "modo_nocturno"
        private const val KEY_FOCUS = "enfoque_infinito"
        private const val KEY_HOOD = "guia_capo_grados"

        /** La pantalla principal abierta (la usa Ajustes, que es otra pantalla). */
        var instance: MainActivity? = null
            private set

        /** Por debajo de esto el kicker avisa de que queda poco espacio. */
        private const val LOW_SPACE_GB = 2f

        /** A partir de aquí avisamos en ámbar. */
        const val HEAT_WARN_C = 45f
        /** A partir de aquí paramos de grabar para no dañar la batería. */
        const val HEAT_STOP_C = 50f
        /** Por debajo de esto volvemos a grabar solos. */
        const val HEAT_RESUME_C = 42f
    }
}
