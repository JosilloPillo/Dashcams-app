package es.dashcams.app

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import es.dashcams.app.databinding.ActivityGalleryBinding
import es.dashcams.app.databinding.ItemClipBinding
import es.dashcams.app.databinding.ItemEventGroupBinding
import es.dashcams.app.databinding.ItemGalleryHeaderBinding
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Pantalla Clips, con dos pestañas:
 *  - Eventos: lo guardado con GUARDAR, la voz o un mando (no se borra nunca solo).
 *  - Bucle: la grabación normal, que se va borrando (los más viejos primero). Desde aquí se puede guardar un tramo.
 */
class GalleryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityGalleryBinding
    private lateinit var storage: ClipStorage
    private val adapter = ClipAdapter(
        onPlay = { PlayerActivity.open(this, it) },
        onShare = { ClipActions.share(this, it) },
        onDelete = { confirmDelete(it) },
        onKeep = { keep(it) },
        onTab = { loop -> showLoop = loop; refresh() },
        onDeleteAll = { confirmDeleteAll() },
        nameOf = { storage.nameOf(it) },
        onRename = { rename(it) },
    )
    private var showLoop = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityGalleryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        storage = ClipStorage(this)
        binding.btnBack.setOnClickListener { finish() }
        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        // El tramo que se está grabando ahora mismo no se enseña (aún no está terminado)
        val recordingNow = DashcamController.activeFiles
        val list = if (showLoop) storage.loopSegments().filter { it !in recordingNow }.reversed() else storage.savedClips()
        // En Bucle: cuántos tramos hay y de cuándo es el más viejo, para ver que se van borrando
        val oldestText = if (showLoop && list.isNotEmpty()) {
            val oldest = ClipNames.timeOf(list.last())
            val sameDay = android.text.format.DateUtils.isToday(oldest)
            val time = SimpleDateFormat(if (sameDay) "HH:mm" else "dd/MM HH:mm", Locale.getDefault())
                .format(java.util.Date(oldest))
            resources.getQuantityString(R.plurals.loop_oldest, list.size, list.size, time)
        } else null
        val saved = storage.savedClips().sumOf { it.length() }
        adapter.submit(list, showLoop, storage.loopUsedBytes(), storage.loopLimitBytes(), oldestText, saved, storage.freeBytes())
    }

    private fun confirmDelete(file: File) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_title)
            .setMessage(ClipNames.title(file) + "\n" + ClipNames.subtitle(this, file))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                storage.delete(file)
                refresh()
            }
            .show()
    }

    /** Nombre propio para un evento (solo en la app: los ficheros no cambian de nombre). */
    private fun rename(group: EventGroup) {
        val dp = resources.displayMetrics.density
        val input = android.widget.EditText(this).apply {
            setText(storage.nameOf(group.files.first()) ?: "")
            setSelection(text.length)
            hint = getString(R.string.rename_hint)
            isSingleLine = true
            filters = arrayOf(android.text.InputFilter.LengthFilter(40))
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val box = android.widget.FrameLayout(this).apply {
            setPadding((24 * dp).toInt(), (8 * dp).toInt(), (24 * dp).toInt(), 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.rename_title)
            .setMessage(R.string.rename_text)
            .setView(box)
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.rename_clear) { _, _ ->
                storage.setName(group.files, null)
                refresh()
            }
            .setPositiveButton(R.string.rename_save) { _, _ ->
                storage.setName(group.files, input.text.toString())
                refresh()
            }
            .show()
    }

    /** Borra todos los clips guardados (pestaña Eventos), después de confirmarlo. */
    private fun confirmDeleteAll() {
        val files = storage.savedClips()
        if (files.isEmpty()) return
        val mb = files.sumOf { it.length() } / (1024 * 1024)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_all_title)
            .setMessage(resources.getQuantityString(R.plurals.delete_all_message, files.size, files.size, mb))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete_all_confirm) { _, _ ->
                val failed = files.count { !storage.delete(it) }
                Toast.makeText(
                    this,
                    if (failed == 0) getString(R.string.toast_all_deleted)
                    else resources.getQuantityString(R.plurals.toast_delete_failed, failed, failed),
                    Toast.LENGTH_SHORT
                ).show()
                refresh()
            }
            .show()
    }

    /** Pasa un tramo de "Bucle" a "Eventos" para que no se borre. */
    private fun keep(file: File) {
        val stamp = ClipNames.stampOf(file) ?: ClipStorage.stamp(file.lastModified())
        if (storage.protect(file, stamp, 2) != null) {
            Toast.makeText(this, getString(R.string.toast_moved_to_events), Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, getString(R.string.toast_move_failed), Toast.LENGTH_SHORT).show()
        }
        refresh()
    }
}

/**
 * Lista de la pantalla Clips. La posición 0 es la cabecera (kicker, título con palabra en degradado,
 * pestañas y carriles); el resto, una tarjeta blanca por clip.
 */
/** Cabecera de un grupo de vídeos de un mismo evento en la lista. */
class EventGroup(val files: List<File>)

class ClipAdapter(
    private val onPlay: (File) -> Unit,
    private val onShare: (File) -> Unit,
    private val onDelete: (File) -> Unit,
    private val onKeep: (File) -> Unit,
    private val onTab: (Boolean) -> Unit,
    private val onDeleteAll: () -> Unit,
    private val nameOf: (File) -> String? = { null },
    private val onRename: (EventGroup) -> Unit = {},
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    /** Filas de la lista: un [File] por clip y, en Eventos, un [String] con la cabecera de cada evento. */
    private var items: List<Any> = emptyList()
    private var loop = false
    private val animated = mutableSetOf<String>()

    class HeaderHolder(val binding: ItemGalleryHeaderBinding) : RecyclerView.ViewHolder(binding.root)
    class ClipHolder(val binding: ItemClipBinding) : RecyclerView.ViewHolder(binding.root)
    class GroupHolder(val binding: ItemEventGroupBinding) : RecyclerView.ViewHolder(binding.root)

    @android.annotation.SuppressLint("NotifyDataSetChanged")
    private var loopBytes = 0L

    private var loopLimit = 0L

    private var loopOldest: String? = null
    private var savedBytes = 0L
    private var freeBytes = 0L
    /** La explicación de la cabecera solo se ve al pulsar «?». */
    private var helpOpen = false

    fun submit(
        list: List<File>, showingLoop: Boolean, usedLoopBytes: Long = 0L, limitBytes: Long = 0L, oldest: String? = null,
        savedBytesTotal: Long = 0L, freeBytesNow: Long = 0L,
    ) {
        loopOldest = oldest
        savedBytes = savedBytesTotal
        freeBytes = freeBytesNow
        loopBytes = usedLoopBytes
        loopLimit = limitBytes
        items = if (showingLoop) list else ClipNames.eventGroups(list).flatMap { listOf(EventGroup(it)) + it }
        loop = showingLoop
        notifyDataSetChanged()
    }

    override fun getItemViewType(position: Int): Int = when {
        position == 0 -> TYPE_HEADER
        items[position - 1] is EventGroup -> TYPE_GROUP
        else -> TYPE_CLIP
    }

    override fun getItemCount(): Int = items.size + 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_HEADER -> HeaderHolder(ItemGalleryHeaderBinding.inflate(inflater, parent, false))
            TYPE_GROUP -> GroupHolder(ItemEventGroupBinding.inflate(inflater, parent, false))
            else -> ClipHolder(ItemClipBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (holder) {
            is HeaderHolder -> bindHeader(holder.binding)
            is GroupHolder -> {
                val group = items[position - 1] as EventGroup
                val name = nameOf(group.files.first())
                holder.binding.groupName.text = name
                holder.binding.groupName.isVisible = name != null
                holder.binding.groupTitle.text = ClipNames.groupTitle(holder.binding.root.context, group.files)
                holder.binding.groupHeader.setOnClickListener { onRename(group) }
            }
            is ClipHolder -> bindClip(holder.binding, position)
        }
    }

    private fun bindHeader(b: ItemGalleryHeaderBinding) {
        val ctx = b.root.context
        if (loop) {
            b.kickerText.setText(R.string.tab_loop)
            b.title.text = Brand.highlight(ctx.getString(R.string.tab_loop), ctx.getString(R.string.tab_loop_highlight))
            b.subtitle.text = ctx.getString(R.string.loop_subtitle)
            b.info.text = loopOldest ?: ""
            b.emptyText.setText(R.string.loop_empty)
        } else {
            b.kickerText.setText(R.string.gallery_kicker)
            b.title.text = Brand.highlight(ctx.getString(R.string.gallery_title), ctx.getString(R.string.gallery_title_highlight))
            b.subtitle.setText(R.string.gallery_subtitle)
            b.emptyText.setText(R.string.gallery_empty)
        }
        b.info.isVisible = loop && loopOldest != null
        bindStorage(b)
        b.subtitle.isVisible = helpOpen
        b.btnHelp.setBackgroundResource(if (helpOpen) R.drawable.bg_tab_selected else R.drawable.bg_pill_button)
        b.btnHelp.setTextColor(
            ContextCompat.getColor(ctx, if (helpOpen) R.color.azul_marino else android.R.color.white)
        )
        b.btnHelp.setOnClickListener {
            helpOpen = !helpOpen
            notifyItemChanged(0)
        }
        b.emptyText.isVisible = items.isEmpty()
        b.btnDeleteAll.isVisible = !loop && items.isNotEmpty()
        b.btnDeleteAll.setOnClickListener { onDeleteAll() }

        // Pestaña elegida: pastilla blanca con texto azul marino; la otra, translúcida
        val navy = ContextCompat.getColor(ctx, R.color.azul_marino)
        val white = ContextCompat.getColor(ctx, android.R.color.white)
        b.tabEvents.setBackgroundResource(if (!loop) R.drawable.bg_tab_selected else R.drawable.bg_tab)
        b.tabEvents.setTextColor(if (!loop) navy else white)
        b.tabLoop.setBackgroundResource(if (loop) R.drawable.bg_tab_selected else R.drawable.bg_tab)
        b.tabLoop.setTextColor(if (loop) navy else white)
        b.tabEvents.setOnClickListener { if (loop) onTab(false) }
        b.tabLoop.setOnClickListener { if (!loop) onTab(true) }

        if (animated.add("header")) {
            Brand.enter(b.kicker, delayMs = 50, fromDp = -12f, durationMs = 400)
            Brand.enter(b.title, delayMs = 150, fromDp = 20f)
        }
    }

    /** Tarjeta de almacenamiento: bucle ocupado / límite, guardados y lo que queda libre en el bucle. */
    private fun bindStorage(b: ItemGalleryHeaderBinding) {
        val ctx = b.root.context
        val title = android.text.SpannableStringBuilder()
            .append(ctx.getString(R.string.tab_loop)).append("  ").append(size(loopBytes))
        val start = title.length
        title.append(" / ").append(size(loopLimit))
        title.setSpan(
            android.text.style.ForegroundColorSpan(ContextCompat.getColor(ctx, R.color.texto_suave)),
            start, title.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        b.storageTitle.text = title
        // Cuánto cabe en el bucle (unos 7 min por GB en Full HD)
        val minutes = loopLimit / ClipStorage.GB * 7
        b.storageTime.text = if (minutes >= 60) {
            "≈ " + String.format(java.util.Locale("es", "ES"), "%.1f h", minutes / 60.0)
        } else {
            "≈ $minutes min"
        }
        b.storageSavedText.text = ctx.getString(R.string.storage_saved, size(savedBytes))
        // Libre dentro del espacio del bucle (lo que queda hasta el límite elegido en Ajustes)
        b.storageFreeText.text = ctx.getString(R.string.storage_free, size((loopLimit - loopBytes).coerceAtLeast(0L)))

        // Barra: bucle + guardados sobre (límite del bucle + guardados). Lo que haya se ve aunque sea poco.
        val total = (loopLimit + savedBytes).coerceAtLeast(1L).toFloat()
        fun weight(bytes: Long) = if (bytes <= 0) 0f else maxOf(bytes / total, 0.012f)
        val wLoop = weight(loopBytes)
        val wSaved = weight(savedBytes)
        (b.storageLoop.layoutParams as android.widget.LinearLayout.LayoutParams).weight = wLoop
        (b.storageSaved.layoutParams as android.widget.LinearLayout.LayoutParams).weight = wSaved
        (b.storageRest.layoutParams as android.widget.LinearLayout.LayoutParams).weight = maxOf(0f, 1f - wLoop - wSaved)
        b.storageBar.clipToOutline = true
        b.storageBar.requestLayout()
    }

    /** "24 MB" o "8,0 GB". */
    private fun size(bytes: Long): String {
        val es = java.util.Locale("es", "ES")
        return if (bytes < ClipStorage.GB) String.format(es, "%d MB", bytes / (1024 * 1024))
        else String.format(es, "%.1f GB", bytes / ClipStorage.GB.toDouble())
    }

    private fun bindClip(b: ItemClipBinding, position: Int) {
        val ctx = b.root.context
        val file = items[position - 1] as File
        b.title.text = ClipNames.title(file)
        b.btnPlay.setOnClickListener { onPlay(file) }
        b.root.setOnClickListener { onPlay(file) }
        b.btnShare.setOnClickListener { onShare(file) }

        if (loop) {
            // Tramo de la grabación normal: se puede guardar como evento
            b.partCircle.text = ClipNames.cameraBadge(file)
            b.subtitle.text = ClipNames.loopSubtitle(b.root.context, file)
            b.btnDelete.setText(R.string.keep)
            b.btnDelete.setTextColor(ContextCompat.getColor(ctx, R.color.verde_ok))
            b.btnDelete.setOnClickListener { onKeep(file) }
        } else {
            b.partCircle.text = ClipNames.cameraBadge(file)
            b.subtitle.text = ClipNames.subtitle(b.root.context, file)
            b.btnDelete.setText(R.string.delete)
            b.btnDelete.setTextColor(ContextCompat.getColor(ctx, R.color.rojo_marca))
            b.btnDelete.setOnClickListener { onDelete(file) }
        }

        // Las tarjetas entran con rebote desde la derecha, una detrás de otra (solo la primera vez)
        if (animated.add(file.name)) {
            Brand.pop(b.root, delayMs = 150L + 60L * minOf(position - 1, 6), fromRightDp = 60f)
        } else {
            b.root.animate().cancel()
            b.root.alpha = 1f
            b.root.scaleX = 1f
            b.root.scaleY = 1f
            b.root.translationX = 0f
        }
    }

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_CLIP = 1
        private const val TYPE_GROUP = 2
    }
}

/**
 * Lee los nombres de los vídeos y los convierte en textos legibles.
 * Nombre actual:   dashcams.es_2026-11-24_22-07-15_0008_N_F.mp4 (E en vez de N si es un evento)
 * Nombres antiguos (se siguen entendiendo): dashcams.es_23-11-2026_13-15-00_F.mp4,
 *   dashcams.es_evento_23-11-2026_13-15-00_parte1_F.mp4, tramo_20261118_210412.mp4, evento_20261118_210412_parte2.mp4
 */
object ClipNames {
    private val isoStamp = Regex("""(\d{4})-(\d{2})-(\d{2})_(\d{2})-(\d{2})-(\d{2})""")
    private val dmyStamp = Regex("""(\d{2})-(\d{2})-(\d{4})_(\d{2})-(\d{2})-(\d{2})""")
    private val oldStamp = Regex("""(?:evento|tramo)_(\d{4})(\d{2})(\d{2})_(\d{2})(\d{2})(\d{2})""")
    private val partRe = Regex("""_parte(\d)""")
    private val seqRe = Regex("""_(\d{4})_([NE])_""")
    private val camPattern = Regex("""_(F|I|FI)\.mp4$""")

    /** Clips guardados a menos de esto unos de otros cuentan como el mismo evento. */
    private const val SAME_EVENT_MS = 75_000L

    /** [día, mes, año, hora, minuto, segundo] del nombre, o null si no se entiende. */
    private fun fields(file: File): List<String>? {
        isoStamp.find(file.name)?.let { m ->
            val g = m.groupValues
            return listOf(g[3], g[2], g[1], g[4], g[5], g[6])
        }
        dmyStamp.find(file.name)?.let { return it.groupValues.drop(1) }
        oldStamp.find(file.name)?.let { m ->
            val g = m.groupValues
            return listOf(g[3], g[2], g[1], g[4], g[5], g[6])
        }
        return null
    }

    fun title(file: File): String {
        val f = fields(file) ?: return file.name
        return "${f[0]}/${f[1]}/${f[2]} · ${f[3]}:${f[4]}:${f[5]}"
    }

    /** "2026-11-24_22-07-15" a partir del nombre del fichero. */
    fun stampOf(file: File): String? =
        fields(file)?.let { "${it[2]}-${it[1]}-${it[0]}_${it[3]}-${it[4]}-${it[5]}" }

    /** Momento del clip (o del evento, en los nombres antiguos) para ordenar. */
    fun timeOf(file: File): Long {
        val stamp = stampOf(file) ?: return file.lastModified()
        return try {
            SimpleDateFormat(ClipStorage.STAMP_FORMAT, Locale.US).parse(stamp)?.time ?: file.lastModified()
        } catch (e: Exception) {
            file.lastModified()
        }
    }

    /** Número de grabación (0008), o null en nombres antiguos. */
    fun seqOf(file: File): String? = seqRe.find(file.name)?.groupValues?.get(1)

    fun isEvent(file: File): Boolean =
        file.name.contains("evento_") || seqRe.find(file.name)?.groupValues?.get(2) == "E"

    /** 1, 2 o 3 en los eventos de versiones antiguas; null en el resto. */
    fun part(file: File): Int? =
        if (file.name.contains("evento_")) partRe.find(file.name)?.groupValues?.get(1)?.toIntOrNull() else null

    /**
     * Agrupa los clips guardados en eventos: los que se grabaron seguidos (o a la vez, carretera e
     * interior) van juntos. [saved] tiene que venir ordenado del más reciente al más viejo.
     */
    fun eventGroups(saved: List<File>): List<List<File>> {
        val groups = mutableListOf<MutableList<File>>()
        var last = Long.MIN_VALUE
        for (f in saved) {
            val t = timeOf(f)
            if (groups.isEmpty() || last - t > SAME_EVENT_MS) groups.add(mutableListOf())
            groups.last().add(f)
            last = t
        }
        // Dentro de cada evento, en orden de tiempo y la carretera antes que el interior
        return groups.map { g ->
            g.sortedWith(compareBy<File> { timeOf(it) }.thenBy { part(it) ?: 0 }.thenBy { cameraBadge(it) })
        }
    }

    /** Todos los clips del mismo evento que [file], en orden. */
    fun eventParts(file: File, saved: List<File>): List<File> {
        if (!isEvent(file)) return if (file.exists()) listOf(file) else emptyList()
        return eventGroups(saved).firstOrNull { file in it } ?: listOf(file)
    }

    /** "F" (carretera), "I" (interior), "FI" (vídeo combinado de la 0.8) o "" en clips de versiones antiguas. */
    fun camera(file: File): String = camPattern.find(file.name)?.groupValues?.get(1) ?: ""

    /** Letra del círculo de la tarjeta. Los clips antiguos no la llevan: se asume la carretera. */
    fun cameraBadge(file: File): String = camera(file).ifEmpty { "F" }

    fun cameraText(ctx: Context, file: File): String = ctx.getString(
        when (cameraBadge(file)) {
            "I" -> R.string.cam_inside
            "FI" -> R.string.cam_both
            else -> R.string.cam_road
        }
    )

    private fun seqText(ctx: Context, file: File): String =
        seqOf(file)?.let { " · " + ctx.getString(R.string.clip_number, it) } ?: ""

    fun subtitle(ctx: Context, file: File): String {
        val part = when (part(file)) {
            1 -> " · " + ctx.getString(R.string.part_before)
            2 -> " · " + ctx.getString(R.string.part_event)
            3 -> " · " + ctx.getString(R.string.part_after)
            else -> seqText(ctx, file)
        }
        val mb = file.length() / (1024 * 1024)
        return "${cameraText(ctx, file)}$part · $mb MB"
    }

    /** Cabecera de un evento en la lista: "24/11/2026 · 22:07 · 2 vídeos". */
    fun groupTitle(ctx: Context, group: List<File>): String {
        val f = fields(group.first())
        val n = group.size
        val videos = ctx.resources.getQuantityString(R.plurals.videos, n, n)
        return if (f == null) videos else "${f[0]}/${f[1]}/${f[2]} · ${f[3]}:${f[4]} · $videos"
    }

    fun loopSubtitle(ctx: Context, file: File): String {
        val mb = file.length() / (1024 * 1024)
        return "${cameraText(ctx, file)}${seqText(ctx, file)} · ${ctx.getString(R.string.loop_will_delete)} · $mb MB"
    }
}
