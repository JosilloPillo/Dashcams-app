package es.dashcams.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import es.dashcams.app.databinding.ActivityPlayerBinding
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Reproductor de la app: se abre al momento, va fotograma a fotograma y a cámara lenta, enseña la
 * velocidad y el recorrido del clip, y deja protegerlo o desprotegerlo, guardarlo en la galería,
 * compartirlo, sacar un informe en PDF o borrarlo.
 */
class PlayerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPlayerBinding
    private lateinit var storage: ClipStorage
    private lateinit var file: File
    private var player: ExoPlayer? = null
    private var track: TrackLog.Track? = null
    private var clipStart = 0L
    private var resumeAt = 0L
    private var speedIndex = 0
    private var busy = false
    private var scrubbing = false
    private val ui = Handler(Looper.getMainLooper())
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private val askStorage = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) exportToGallery()
        else Toast.makeText(this, R.string.player_export_no_permission, Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        storage = ClipStorage(this)
        val f = intent.getStringExtra(EXTRA_FILE)?.let { File(it) }
        if (f == null || !f.exists()) {
            Toast.makeText(this, R.string.player_missing, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        file = f
        clipStart = ClipNames.timeOf(file)
        track = TrackLog.read(file)
        resumeAt = savedInstanceState?.getLong(STATE_POSITION) ?: 0L

        binding.btnBack.setOnClickListener { finish() }
        binding.btnSpeed.setOnClickListener { cycleSpeed() }
        binding.btnFrameBack.setOnClickListener { stepFrame(-1) }
        binding.btnFrameNext.setOnClickListener { stepFrame(1) }
        binding.btnProtect.setOnClickListener { toggleProtect() }
        binding.btnShare.setOnClickListener { if (file.exists()) ClipActions.share(this, file) }
        binding.btnShareTop.setOnClickListener { if (file.exists()) ClipActions.share(this, file) }
        binding.btnExport.setOnClickListener { exportToGallery() }
        binding.btnReport.setOnClickListener { makeReport() }
        binding.btnDelete.setOnClickListener { confirmDelete() }
        binding.btnMap.setOnClickListener { openMap() }
        binding.btnOtherApp.setOnClickListener { ClipActions.openWithOtherApp(this, file) }
        binding.speedGraph.onSeek = { ms -> player?.seekTo(ms) }

        // Play/pausa: lo único que va encima del vídeo. Tocar el vídeo lo vuelve a enseñar.
        binding.btnPlay.setOnClickListener { togglePlay() }
        binding.playerView.setOnClickListener { showPlayButton() }

        // Barra de tiempo fuera del vídeo
        binding.timeBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (!fromUser) return
                binding.timeNow.text = formatTime(value.toLong())
                player?.seekTo(value.toLong())
            }

            override fun onStartTrackingTouch(bar: SeekBar) {
                scrubbing = true
                showPlayButton()
            }

            override fun onStopTrackingTouch(bar: SeekBar) {
                scrubbing = false
                player?.seekTo(bar.progress.toLong())
                showPlayButton()
            }
        })
        binding.speedGraph.setData(track, clipStart)
        binding.routeView.setData(track)

        // Explicaciones plegadas detrás de un «?»
        Help.attach(binding.helpSpeed, binding.speedHelp)
        Help.attach(binding.helpRoute, binding.routeLegend)

        fitPlayer()
        bindTexts()
    }

    override fun onStart() {
        super.onStart()
        initPlayer()
    }

    override fun onStop() {
        releasePlayer()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(STATE_POSITION, player?.currentPosition ?: resumeAt)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        fitPlayer()
    }

    /** En vertical, vídeo 16:9 a lo ancho; en horizontal, casi toda la pantalla. */
    private fun fitPlayer() {
        val dm = resources.displayMetrics
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val lp = binding.playerView.layoutParams
        lp.height = if (landscape) (dm.heightPixels * 0.82f).toInt() else dm.widthPixels * 9 / 16
        binding.playerView.layoutParams = lp
    }

    private fun initPlayer() {
        if (player != null || !::file.isInitialized) return
        val p = ExoPlayer.Builder(this).build()
        binding.playerView.player = p
        p.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        p.setPlaybackSpeed(SPEEDS[speedIndex])
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) updateProgress()
                if (playbackState == Player.STATE_ENDED) showPlayButton()
                updatePlayIcon()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updatePlayIcon()
                showPlayButton()
            }
        })
        p.prepare()
        if (resumeAt > 0) p.seekTo(resumeAt)
        p.playWhenReady = true
        player = p
        ui.post(progress)
    }

    private fun releasePlayer() {
        ui.removeCallbacks(progress)
        ui.removeCallbacks(hidePlay)
        player?.let {
            resumeAt = it.currentPosition
            it.release()
        }
        player = null
        binding.playerView.player = null
    }

    private val progress = object : Runnable {
        override fun run() {
            updateProgress()
            ui.postDelayed(this, 200L)
        }
    }

    private fun updateProgress() {
        val p = player ?: return
        val pos = p.currentPosition
        val duration = p.duration.takeIf { it > 0 } ?: 0L
        binding.speedGraph.update(pos, duration)
        if (duration > 0 && binding.timeBar.max != duration.toInt()) {
            binding.timeBar.max = duration.toInt()
            binding.timeTotal.text = formatTime(duration)
        }
        if (!scrubbing) {
            binding.timeBar.progress = pos.toInt()
            binding.timeNow.text = formatTime(pos)
        }
        val now = clipStart + pos
        binding.routeView.update(now)
        val point = track?.pointAt(now)?.takeIf { kotlin.math.abs(it.time - now) < 5_000L }
        val speed = if (point != null && point.kmh >= 0f) "${point.kmh.toInt()} km/h" else "-- km/h"
        binding.liveText.text = getString(R.string.player_live, clock.format(Date(now)), speed)
    }

    private fun togglePlay() {
        val p = player ?: return
        when {
            p.playbackState == Player.STATE_ENDED -> {
                p.seekTo(0)
                p.play()
            }
            p.isPlaying -> p.pause()
            else -> p.play()
        }
    }

    private fun updatePlayIcon() {
        val playing = player?.isPlaying == true
        binding.btnPlay.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
    }

    /** Enseña el play/pausa; si se está reproduciendo, se esconde solo a los 2,5 s. */
    private fun showPlayButton() {
        ui.removeCallbacks(hidePlay)
        binding.btnPlay.animate().cancel()
        binding.btnPlay.alpha = 1f
        binding.btnPlay.visibility = android.view.View.VISIBLE
        if (player?.isPlaying == true) ui.postDelayed(hidePlay, 2_500L)
    }

    private val hidePlay = Runnable {
        if (player?.isPlaying == true && !scrubbing) {
            binding.btnPlay.animate().alpha(0f).setDuration(250)
                .withEndAction { binding.btnPlay.visibility = android.view.View.GONE }
                .start()
        }
    }

    private fun formatTime(ms: Long): String {
        val s = ms / 1000
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    }

    private fun cycleSpeed() {
        Brand.bump(binding.btnSpeed)
        speedIndex = (speedIndex + 1) % SPEEDS.size
        player?.setPlaybackSpeed(SPEEDS[speedIndex])
        binding.btnSpeed.text = SPEED_LABELS[speedIndex]
    }

    /** Avanza o retrocede un fotograma (los vídeos van a 30 por segundo). */
    private fun stepFrame(direction: Int) {
        val p = player ?: return
        p.pause()
        val duration = p.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        p.seekTo((p.currentPosition + direction * FRAME_MS).coerceIn(0L, duration))
    }

    private fun bindTexts() {
        // Con nombre propio: el nombre arriba y la fecha en la línea de debajo
        val name = storage.nameOf(file)
        binding.title.text = name ?: ClipNames.title(file)
        binding.subtitle.text = if (name != null) ClipNames.title(file) + " · " + ClipNames.subtitle(this, file)
        else ClipNames.subtitle(this, file)
        val isProt = storage.isProtected(file)
        // Protegido: botón en amarillo con el candado cerrado (tocar para desproteger)
        binding.btnProtect.setBackgroundResource(if (isProt) R.drawable.bg_tile_on else R.drawable.bg_tile)
        binding.protectIcon.setImageResource(if (isProt) R.drawable.ic_lock else R.drawable.ic_lock_open)
        binding.protectLabel.setText(if (isProt) R.string.player_protected else R.string.player_protect)
        // Solo un aviso corto si el clip está en el bucle (se borrará solo); protegido no hace falta
        binding.statusText.isVisible = !isProt
        binding.statusText.setText(R.string.player_loop_short)

        val t = track
        binding.summaryText.text = if (t == null) {
            getString(R.string.player_no_gps)
        } else {
            buildList {
                if (t.maxKmh >= 0f) add(getString(R.string.player_max_speed, t.maxKmh.toInt()))
                if (t.points.size >= 2) {
                    val m = t.distanceM
                    add(
                        if (m >= 1000) getString(R.string.player_distance_km, String.format(Locale.getDefault(), "%.1f", m / 1000))
                        else getString(R.string.player_distance_m, m.toInt())
                    )
                }
                t.impacts.forEach {
                    add(
                        getString(
                            R.string.player_impact_line,
                            String.format(Locale.getDefault(), "%.1f", it.g),
                            clock.format(Date(it.time))
                        )
                    )
                }
            }.joinToString("\n")
        }
        binding.btnMap.isEnabled = t?.points?.isNotEmpty() == true
        binding.btnMap.alpha = if (binding.btnMap.isEnabled) 1f else 0.45f
    }

    private fun toggleProtect() {
        if (!file.exists()) return
        if (storage.isProtected(file)) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.player_unprotect_title)
                .setMessage(R.string.player_unprotect_text)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.player_unprotect) { _, _ ->
                    val moved = storage.unprotect(file)
                    if (moved != null) {
                        file = moved
                        Toast.makeText(this, R.string.player_unprotected_toast, Toast.LENGTH_SHORT).show()
                    }
                    bindTexts()
                }
                .show()
        } else {
            val stamp = ClipNames.stampOf(file) ?: ClipStorage.stamp(file.lastModified())
            val moved = storage.protect(file, stamp, 2)
            if (moved != null) {
                file = moved
                Brand.bump(binding.btnProtect)
                Toast.makeText(this, R.string.player_protected_toast, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, R.string.toast_move_failed, Toast.LENGTH_SHORT).show()
            }
            bindTexts()
        }
    }

    private fun exportToGallery() {
        if (busy || !file.exists()) return
        if (ClipActions.needsStoragePermission() &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            askStorage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        busy = true
        Toast.makeText(this, R.string.player_exporting, Toast.LENGTH_SHORT).show()
        val source = file
        thread(name = "a-galeria") {
            val ok = ClipActions.exportToGallery(applicationContext, source)
            runOnUiThread {
                busy = false
                Toast.makeText(
                    this,
                    if (ok) R.string.player_exported else R.string.player_export_failed,
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun makeReport() {
        if (busy || !file.exists()) return
        busy = true
        Toast.makeText(this, R.string.player_report_making, Toast.LENGTH_SHORT).show()
        val source = file
        val data = track
        thread(name = "informe") {
            val pdf = try {
                IncidentReport.create(applicationContext, source, data)
            } catch (e: Throwable) {
                Reports.error("Informe PDF", e)
                null
            }
            runOnUiThread {
                busy = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (pdf != null) ClipActions.sharePdf(this, pdf)
                else Toast.makeText(this, R.string.player_report_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun confirmDelete() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_title)
            .setMessage(ClipNames.title(file) + "\n" + ClipNames.subtitle(this, file))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                releasePlayer()
                storage.delete(file)
                finish()
            }
            .show()
    }

    /** Abre el mapa (Google Maps o el navegador) en el punto del momento que se está viendo. */
    private fun openMap() {
        val now = clipStart + (player?.currentPosition ?: 0L)
        val p = track?.pointAt(now) ?: return
        val url = "https://www.google.com/maps/search/?api=1&query=" +
            String.format(Locale.US, "%.6f,%.6f", p.lat, p.lon)
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Toast.makeText(this, R.string.player_no_map_app, Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        const val EXTRA_FILE = "clip"
        private const val STATE_POSITION = "posicion"
        private const val FRAME_MS = 33L
        private val SPEEDS = floatArrayOf(1f, 0.5f, 0.25f)
        private val SPEED_LABELS = arrayOf("1×", "0,5×", "0,25×")

        fun open(activity: android.app.Activity, file: File) {
            activity.startActivity(Intent(activity, PlayerActivity::class.java).putExtra(EXTRA_FILE, file.absolutePath))
        }
    }
}
