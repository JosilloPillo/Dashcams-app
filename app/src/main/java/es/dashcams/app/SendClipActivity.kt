package es.dashcams.app

import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Patterns
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.isVisible
import com.google.android.material.textfield.TextInputEditText
import es.dashcams.app.databinding.ActivitySendBinding
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Formulario para enviar un evento guardado a dashcams.es.
 * Mismos campos y condiciones que el formulario de la web.
 */
class SendClipActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySendBinding
    private val prefs by lazy { getSharedPreferences("ajustes", MODE_PRIVATE) }
    private val main = Handler(Looper.getMainLooper())
    private val spanish = Locale.forLanguageTag("es-ES")
    private val parts = mutableListOf<Pair<CheckBox, File>>()
    private var sending = false

    private val blockBackWhileSending = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            Toast.makeText(this@SendClipActivity, getString(R.string.send_wait), Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySendBinding.inflate(layoutInflater)
        setContentView(binding.root)
        onBackPressedDispatcher.addCallback(this, blockBackWhileSending)
        binding.btnBack.setOnClickListener { onBackPressedDispatcher.onBackPressed() }

        // Cabecera como en los vídeos: kicker y título con una palabra en degradado
        binding.title.text = Brand.highlight(getString(R.string.send_heading), getString(R.string.send_heading_highlight))
        Brand.enter(binding.kicker, delayMs = 50, fromDp = -12f, durationMs = 400)
        Brand.enter(binding.title, delayMs = 150, fromDp = 20f)
        // La carretera solo se mueve mientras se sube el vídeo
        binding.lanes.running = false

        val chosen = intent.getStringExtra(EXTRA_FILE)?.let { File(it) }
        // Sin los vídeos vacíos o rotos (de cuando la cámara no llegó a grabar): no sirven para nada
        val eventFiles = if (chosen == null) emptyList()
        else ClipNames.eventParts(chosen, ClipStorage(this).savedClips()).filter { it == chosen || it.length() >= ClipStorage.MIN_USEFUL_BYTES }
        if (eventFiles.isEmpty()) {
            Toast.makeText(this, getString(R.string.send_not_found), Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val store = ClipStorage(this)
        val customName = store.nameOf(eventFiles.first())
        binding.eventText.text = customName?.let { "«$it» · " + ClipNames.title(eventFiles.first()) }
            ?: getString(R.string.send_event, ClipNames.title(eventFiles.first()))

        val navy = ContextCompat.getColor(this, R.color.azul_marino)
        for (file in eventFiles) {
            val check = CheckBox(this).apply {
                text = ClipNames.subtitle(this@SendClipActivity, file)
                isChecked = true
                setTextColor(navy)
                buttonTintList = ColorStateList.valueOf(navy)
                typeface = ResourcesCompat.getFont(this@SendClipActivity, R.font.public_sans_semibold)
                setOnCheckedChangeListener { _, _ -> updateSize() }
            }
            binding.partsBox.addView(check)
            parts += check to file
        }
        // Si el suceso quedó partido, los minutos de al lado se pueden añadir (sin marcar de serie)
        val groupStart = eventFiles.minOf { ClipNames.timeOf(it) }
        for (file in store.neighbors(eventFiles, DashcamController.activeFiles)) {
            val side = if (ClipNames.timeOf(file) < groupStart) R.string.send_neighbor_before else R.string.send_neighbor_after
            val check = CheckBox(this).apply {
                text = ClipNames.subtitle(this@SendClipActivity, file) + " · " + getString(side)
                isChecked = false
                setTextColor(navy)
                buttonTintList = ColorStateList.valueOf(navy)
                typeface = ResourcesCompat.getFont(this@SendClipActivity, R.font.public_sans_regular)
                setOnCheckedChangeListener { _, _ -> updateSize() }
            }
            binding.partsBox.addView(check)
            parts += check to file
        }
        // Las partes se envían en orden de tiempo
        parts.sortBy { ClipNames.timeOf(it.second) }
        updateSize()

        // Lo que se rellena siempre igual se recuerda en el móvil (no se manda a ningún sitio hasta enviar).
        binding.inputCorreo.setText(prefs.getString(KEY_CORREO, ""))
        binding.inputAparecer.setText(prefs.getString(KEY_APARECER, ""))
        if (customName != null && value(binding.inputDescripcion).isEmpty()) binding.inputDescripcion.setText(customName)

        binding.btnCondiciones.setOnClickListener { openWeb("https://dashcams.es/condiciones-clips") }
        binding.btnPrivacidad.setOnClickListener { openWeb("https://dashcams.es/privacidad") }
        binding.btnSend.setOnClickListener { send() }
    }

    private fun selectedFiles(): List<File> = parts.filter { it.first.isChecked }.map { it.second }

    private fun updateSize() {
        val bytes = selectedFiles().sumOf { it.length() }
        binding.sizeText.text = getString(R.string.send_total, String.format(spanish, "%.0f", bytes / (1024f * 1024f)))
    }

    private fun value(input: TextInputEditText): String = input.text?.toString()?.trim().orEmpty()

    private fun send() {
        if (sending) return
        val files = selectedFiles()
        val correo = value(binding.inputCorreo)
        binding.layoutCorreo.error = null

        val problem = when {
            files.isEmpty() -> getString(R.string.send_pick_one)
            !Patterns.EMAIL_ADDRESS.matcher(correo).matches() -> {
                binding.layoutCorreo.error = getString(R.string.send_check_email)
                getString(R.string.send_bad_email)
            }
            !(binding.checkAutor.isChecked && binding.checkCesion.isChecked &&
                binding.checkEdad.isChecked && binding.checkPrivacidad.isChecked) ->
                getString(R.string.send_need_checks)
            else -> null
        }
        if (problem != null) {
            showResult(ok = false, title = getString(R.string.send_missing), text = problem)
            return
        }
        binding.resultChip.isVisible = false

        prefs.edit()
            .putString(KEY_CORREO, correo)
            .putString(KEY_APARECER, value(binding.inputAparecer))
            .apply()

        val form = JSONObject()
            .put("correo", correo)
            .put("aparecer", value(binding.inputAparecer))
            .put("lugar", value(binding.inputLugar))
            .put("carretera", value(binding.inputCarretera))
            .put("descripcion", value(binding.inputDescripcion))
            .put("autor", true)
            .put("cesion", true)
            .put("edad", true)
            .put("privacidad", true)

        setSending(true)
        binding.statusText.text = getString(R.string.send_preparing)

        thread(name = "subida-clip") {
            try {
                ClipUploader().send(files, form) { sent, total, index, count ->
                    main.post { showProgress(sent, total, index, count) }
                }
                main.post { onSent(files.size) }
            } catch (e: Exception) {
                val message = (e as? ClipUploader.UploadException)?.let { it.resolve(this) } ?: e.message ?: getString(R.string.send_failed_generic)
                main.post { onFailed(message) }
            }
        }
    }

    private fun showProgress(sent: Long, total: Long, index: Int, count: Int) {
        val percent = if (total > 0) (sent * 100 / total).toInt().coerceIn(0, 99) else 0
        binding.progress.setProgressCompat(percent, true)
        binding.statusText.text = getString(
            R.string.send_progress, index + 1, count, percent,
            String.format(spanish, "%.0f", sent / 1048576f), String.format(spanish, "%.0f", total / 1048576f)
        )
    }

    private fun onSent(count: Int) {
        setSending(false)
        binding.progress.setProgressCompat(100, true)
        val who = value(binding.inputAparecer)
        val thanks = if (who.isNotEmpty() && !who.equals("anónimo", true) && !who.equals("anonimo", true)) ", $who" else ""
        binding.statusText.text = ""
        showResult(
            ok = true,
            title = getString(R.string.send_done_title),
            text = getString(R.string.send_thanks, thanks) + " " +
                resources.getQuantityString(R.plurals.send_received, count, count) + " " +
                getString(R.string.send_will_notify)
        )
        binding.btnSend.setText(R.string.send_done_button)
        binding.btnSend.isEnabled = false
        binding.btnSend.alpha = 0.6f
    }

    private fun onFailed(message: String) {
        setSending(false)
        binding.progress.isVisible = false
        binding.statusText.text = ""
        showResult(ok = false, title = getString(R.string.send_failed_title), text = message)
        binding.btnSend.setText(R.string.send_retry)
    }

    /** Chip de resultado de la guía: check verde si ha ido bien, aviso rojo si no. */
    private fun showResult(ok: Boolean, title: String, text: String) {
        binding.resultIcon.setImageResource(if (ok) R.drawable.ic_check_circle else R.drawable.ic_alert_circle)
        binding.resultTitle.text = title
        binding.resultText.text = text
        binding.resultChip.isVisible = true
        Brand.pop(binding.resultChip, fromRightDp = 40f)
        binding.root.post { binding.root.smoothScrollTo(0, binding.resultChip.bottom) }
    }

    private fun setSending(on: Boolean) {
        sending = on
        blockBackWhileSending.isEnabled = on
        binding.btnSend.isEnabled = !on
        binding.lanes.running = on
        binding.progress.isVisible = true
        if (on) {
            binding.progress.setProgressCompat(0, false)
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        listOf(
            binding.inputCorreo, binding.inputAparecer, binding.inputLugar,
            binding.inputCarretera, binding.inputDescripcion
        ).forEach { it.isEnabled = !on }
        parts.forEach { it.first.isEnabled = !on }
    }

    private fun openWeb(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Toast.makeText(this, url, Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        const val EXTRA_FILE = "archivo"
        private const val KEY_CORREO = "correo"
        private const val KEY_APARECER = "aparecer"
    }
}
