package es.dashcams.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.core.content.FileProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File

/** Acciones sobre un clip que se usan desde la lista de Clips y desde el reproductor. */
object ClipActions {

    /** Carpeta de la galería donde se copian los clips: Películas/Dashcams España. */
    private const val GALLERY_FOLDER = "Dashcams España"

    fun uriFor(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

    /** Compartir: a la web de Dashcams España directamente o con cualquier otra app. */
    fun share(activity: Activity, file: File) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.share_title)
            .setItems(arrayOf(activity.getString(R.string.share_web), activity.getString(R.string.share_other))) { _, which ->
                if (which == 0) {
                    activity.startActivity(
                        Intent(activity, SendClipActivity::class.java)
                            .putExtra(SendClipActivity.EXTRA_FILE, file.absolutePath)
                    )
                } else {
                    shareWithOtherApp(activity, file)
                }
            }
            .show()
    }

    fun shareWithOtherApp(activity: Activity, file: File) {
        val intent = Intent(Intent.ACTION_SEND)
            .setType("video/mp4")
            .putExtra(Intent.EXTRA_STREAM, uriFor(activity, file))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        activity.startActivity(Intent.createChooser(intent, activity.getString(R.string.share_title)))
    }

    /** Abre el vídeo con el reproductor del móvil (por si alguien lo prefiere). */
    fun openWithOtherApp(activity: Activity, file: File) {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uriFor(activity, file), "video/mp4")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            activity.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(activity, R.string.no_player, Toast.LENGTH_LONG).show()
        }
    }

    fun sharePdf(activity: Activity, pdf: File) {
        val intent = Intent(Intent.ACTION_SEND)
            .setType("application/pdf")
            .putExtra(Intent.EXTRA_STREAM, uriFor(activity, pdf))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        activity.startActivity(Intent.createChooser(intent, activity.getString(R.string.player_report_share)))
    }

    /** En Android 9 y anteriores hace falta permiso para escribir en la galería. */
    fun needsStoragePermission(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    /**
     * Copia el clip a la galería del móvil (Películas/Dashcams España), para verlo o pasarlo
     * aunque se desinstale la app. Tarda: llamarlo fuera del hilo principal.
     */
    fun exportToGallery(context: Context, file: File): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/" + GALLERY_FOLDER)
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = resolver.insert(collection, values) ?: return false
            try {
                resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
                    ?: throw IllegalStateException("sin salida")
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                true
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                false
            }
        } else {
            try {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), GALLERY_FOLDER)
                dir.mkdirs()
                val target = File(dir, file.name)
                file.copyTo(target, overwrite = true)
                MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf("video/mp4"), null)
                true
            } catch (e: Exception) {
                false
            }
        }
    }
}
