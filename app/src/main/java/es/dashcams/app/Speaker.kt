package es.dashcams.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Avisos hablados para no tener que mirar el móvil conduciendo: «Clip guardado», «Golpe detectado»…
 * Usa la voz del propio móvil (sin internet). Mientras habla, la música baja un momento.
 */
class Speaker(context: Context) : TextToSpeech.OnInitListener {

    private val appContext = context.applicationContext
    /** Idioma de la app (el de la pantalla), no el del móvil. */
    private val locale: Locale = context.resources.configuration.locales[0] ?: Locale.forLanguageTag("es-ES")
    private val audio = appContext.getSystemService(AudioManager::class.java)
    private var tts: TextToSpeech? = null
    private var ready = false

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        .build()

    var enabled = false
        set(value) {
            field = value
            if (value && tts == null) tts = TextToSpeech(appContext, this)
        }

    override fun onInit(status: Int) {
        val t = tts ?: return
        if (status != TextToSpeech.SUCCESS) return
        val result = t.setLanguage(locale)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            t.setLanguage(Locale.forLanguageTag("es-ES"))
        }
        t.setAudioAttributes(attributes)
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                audio?.abandonAudioFocusRequest(focus)
            }

            @Deprecated("Solo para Android antiguos")
            override fun onError(utteranceId: String?) {
                audio?.abandonAudioFocusRequest(focus)
            }
        })
        ready = true
    }

    /** Dice [text] si los avisos hablados están activados. Devuelve false si no ha podido. */
    fun say(text: String): Boolean {
        val t = tts
        if (!enabled || !ready || t == null) return false
        audio?.requestAudioFocus(focus)
        return t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "aviso") == TextToSpeech.SUCCESS
    }

    fun release() {
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (e: Exception) {
        }
        tts = null
        ready = false
    }
}
