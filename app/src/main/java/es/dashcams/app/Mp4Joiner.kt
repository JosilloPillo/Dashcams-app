package es.dashcams.app

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.max

/**
 * Une varios tramos seguidos de la misma cámara en un solo vídeo, sin volver a codificar (es solo
 * copiar: tarda unos segundos y no pierde calidad). Sirve para compartir un suceso que ha quedado
 * partido entre dos o tres minutos. Tarda: llamarlo fuera del hilo principal.
 */
object Mp4Joiner {

    fun join(files: List<File>, out: File) {
        require(files.isNotEmpty())
        out.parentFile?.mkdirs()
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var started = false
        try {
            // Las pistas (vídeo y sonido) se toman del primer tramo: todos salen del mismo grabador
            val tracks = mutableMapOf<String, Int>()
            var maxInput = 1 shl 20
            val first = MediaExtractor()
            try {
                first.setDataSource(files[0].path)
                for (i in 0 until first.trackCount) {
                    val format = first.getTrackFormat(i)
                    val kind = kindOf(format) ?: continue
                    if (kind in tracks) continue
                    tracks[kind] = muxer.addTrack(format)
                    if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        maxInput = max(maxInput, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                    }
                }
            } finally {
                first.release()
            }
            muxer.setOrientationHint(rotationOf(files[0]))
            muxer.start()
            started = true

            val buffer = ByteBuffer.allocate(max(maxInput, 4 shl 20))
            val info = MediaCodec.BufferInfo()
            var offsetUs = 0L
            for (file in files) {
                val ex = MediaExtractor()
                var lastUs = 0L
                try {
                    ex.setDataSource(file.path)
                    for (i in 0 until ex.trackCount) {
                        val dst = kindOf(ex.getTrackFormat(i))?.let { tracks[it] } ?: continue
                        ex.selectTrack(i)
                        ex.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                        while (true) {
                            val size = ex.readSampleData(buffer, 0)
                            if (size < 0) break
                            val time = ex.sampleTime
                            info.offset = 0
                            info.size = size
                            info.presentationTimeUs = time + offsetUs
                            info.flags = if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                                MediaCodec.BUFFER_FLAG_KEY_FRAME
                            } else {
                                0
                            }
                            muxer.writeSampleData(dst, buffer, info)
                            lastUs = max(lastUs, time)
                            ex.advance()
                        }
                        ex.unselectTrack(i)
                    }
                } finally {
                    ex.release()
                }
                // El siguiente tramo empieza justo después (un fotograma más tarde)
                offsetUs += lastUs + FRAME_US
            }
        } finally {
            if (started) {
                try {
                    muxer.stop()
                } catch (e: Exception) {
                }
            }
            muxer.release()
        }
    }

    private fun kindOf(format: MediaFormat): String? {
        val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
        return when {
            mime.startsWith("video/") -> "video"
            mime.startsWith("audio/") -> "audio"
            else -> null
        }
    }

    private fun rotationOf(file: File): Int {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(file.path)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        } catch (e: Exception) {
            0
        } finally {
            try {
                r.release()
            } catch (e: Exception) {
            }
        }
    }

    private const val FRAME_US = 33_333L
}
