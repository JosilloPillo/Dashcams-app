package es.dashcams.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.camera.effects.Frame
import androidx.core.content.res.ResourcesCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dibuja encima de cada fotograma del vídeo, con el estilo de la guía:
 *  - abajo a la izquierda, una pastilla azul marino translúcida con la fecha y hora (siempre),
 *    la velocidad y las coordenadas (opcionales);
 *  - abajo a la derecha, el escudo y «dashcams.es» con «dashcams» en degradado amarillo;
 *  - arriba a la izquierda, la fuerza G (opcional), en rojo unos segundos tras un golpe.
 *
 * Se llama desde el hilo de la cámara, unas 30 veces por segundo.
 */
class OverlayRenderer(context: Context) {

    private val semibold: Typeface =
        ResourcesCompat.getFont(context, R.font.public_sans_semibold) ?: Typeface.DEFAULT_BOLD
    private val barlow: Typeface =
        ResourcesCompat.getFont(context, R.font.barlow_condensed_bold) ?: Typeface.DEFAULT_BOLD
    private val escudo: Bitmap? = try {
        BitmapFactory.decodeResource(context.resources, R.drawable.escudo)
    } catch (e: Exception) {
        null
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = semibold
    }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xA612132A.toInt() // azul marino profundo al 65 %
    }
    private val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = barlow
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF()
    private val impactPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xD9C8161D.toInt() // rojo de la marca al 85 %
    }
    private val barBack = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40FFFFFF }
    private val barFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val decimal = Locale.forLanguageTag("es-ES")

    private val dateFormat = SimpleDateFormat("dd/MM/yyyy  HH:mm:ss", Locale.US)
    private var lastSecond = -1L
    private var timeText = ""

    fun draw(frame: Frame): Boolean {
        val canvas = frame.overlayCanvas
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

        // El fotograma llega en la orientación del sensor: giramos el lienzo para dibujar "derecho".
        val bw = frame.size.width.toFloat()
        val bh = frame.size.height.toFloat()
        canvas.save()
        val (w, h) = when (frame.rotationDegrees) {
            90 -> {
                canvas.translate(0f, bh)
                canvas.rotate(-90f)
                bh to bw
            }
            180 -> {
                canvas.translate(bw, bh)
                canvas.rotate(-180f)
                bw to bh
            }
            270 -> {
                canvas.translate(bw, 0f)
                canvas.rotate(-270f)
                bh to bw
            }
            else -> bw to bh
        }
        drawUpright(canvas, w, h)
        canvas.restore()
        return true
    }

    private fun drawUpright(canvas: Canvas, w: Float, h: Float) {
        val s = minOf(w, h) / 1080f   // todo está pensado para un vídeo de 1080 px de alto
        val margin = 36f * s
        val pad = 22f * s

        // Fecha y hora: se formatean una vez por segundo
        val now = System.currentTimeMillis()
        val second = now / 1000L
        if (second != lastSecond) {
            lastSecond = second
            timeText = dateFormat.format(Date(now))
        }

        val lines = ArrayList<String>(2)
        lines += if (Telemetry.showSpeed) timeText + "   " + Telemetry.speedText() else timeText
        if (Telemetry.showCoords) lines += Telemetry.coordsText()

        textPaint.textSize = 34f * s
        textPaint.setShadowLayer(3f * s, 0f, 1.5f * s, 0x80000000.toInt())
        val lineHeight = textPaint.textSize * 1.32f
        var textWidth = 0f
        for (line in lines) textWidth = maxOf(textWidth, textPaint.measureText(line))

        val boxW = textWidth + pad * 2
        val boxH = lineHeight * lines.size + pad
        val left = margin
        val bottom = h - margin
        val top = bottom - boxH
        rect.set(left, top, left + boxW, bottom)
        canvas.drawRoundRect(rect, 18f * s, 18f * s, pillPaint)

        var baseline = top + pad / 2 - textPaint.ascent() + (lineHeight - textPaint.textSize) / 2
        for (line in lines) {
            canvas.drawText(line, left + pad, baseline, textPaint)
            baseline += lineHeight
        }

        if (Telemetry.showBrand) drawBrand(canvas, w, h, s, margin)
        if (Telemetry.showGForce) drawGForce(canvas, s, margin, pad, now)
    }

    /** Arriba a la izquierda: «0,4 G» con una barra; tras un golpe, «GOLPE 2,4 G» en rojo 4 s. */
    private fun drawGForce(canvas: Canvas, s: Float, margin: Float, pad: Float, now: Long) {
        val impact = now - Telemetry.impactAt < IMPACT_SHOW_MS
        val g = if (impact) Telemetry.impactG else Telemetry.gForce
        val value = String.format(decimal, "%.1f G", g)
        val text = if (impact) Telemetry.impactLabel + "  " + value else value

        textPaint.textSize = 34f * s
        val barW = 120f * s
        val barH = 10f * s
        val gap = 18f * s
        val textW = textPaint.measureText(text)
        val boxW = pad + textW + (if (impact) 0f else gap + barW) + pad
        val boxH = textPaint.textSize * 1.32f + pad
        rect.set(margin, margin, margin + boxW, margin + boxH)
        canvas.drawRoundRect(rect, 18f * s, 18f * s, if (impact) impactPaint else pillPaint)

        val baseline = rect.centerY() - (textPaint.ascent() + textPaint.descent()) / 2
        canvas.drawText(text, margin + pad, baseline, textPaint)

        if (!impact) {
            // Barra de 0 a 1,5 G: verde, ámbar a partir de 0,5 G y roja a partir de 1 G
            val x = margin + pad + textW + gap
            val y = rect.centerY() - barH / 2
            rect.set(x, y, x + barW, y + barH)
            canvas.drawRoundRect(rect, barH / 2, barH / 2, barBack)
            val frac = (g / 1.5f).coerceIn(0f, 1f)
            if (frac > 0.01f) {
                barFill.color = when {
                    g >= 1f -> 0xFFE0262C.toInt()
                    g >= 0.5f -> 0xFFFBB80C.toInt()
                    else -> 0xFF22A447.toInt()
                }
                rect.set(x, y, x + barW * frac, y + barH)
                canvas.drawRoundRect(rect, barH / 2, barH / 2, barFill)
            }
        }
    }

    private companion object {
        const val IMPACT_SHOW_MS = 4_000L
    }

    /** Escudo + «dashcams.es» abajo a la derecha. */
    private fun drawBrand(canvas: Canvas, w: Float, h: Float, s: Float, margin: Float) {
        brandPaint.textSize = 54f * s
        brandPaint.setShadowLayer(5f * s, 0f, 2f * s, 0x99000000.toInt())
        val part1 = "dashcams"
        val part2 = ".es"
        val w1 = brandPaint.measureText(part1)
        val w2 = brandPaint.measureText(part2)

        val iconH = 72f * s
        val iconW = escudo?.let { iconH * it.width / it.height } ?: 0f
        val gap = if (escudo != null) 12f * s else 0f
        val total = iconW + gap + w1 + w2

        val x0 = w - margin - total
        val iconTop = h - margin - iconH
        escudo?.let {
            rect.set(x0, iconTop, x0 + iconW, iconTop + iconH)
            canvas.drawBitmap(it, null, rect, bitmapPaint)
        }

        val textX = x0 + iconW + gap
        val baseline = iconTop + iconH / 2 - (brandPaint.ascent() + brandPaint.descent()) / 2

        // «dashcams» con el degradado amarillo
        brandPaint.shader = LinearGradient(
            textX, baseline + brandPaint.ascent(), textX + w1, baseline,
            intArrayOf(0xFFFFD84A.toInt(), 0xFFFBB80C.toInt(), 0xFFF68B1F.toInt()),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawText(part1, textX, baseline, brandPaint)
        // «.es» en blanco
        brandPaint.shader = null
        canvas.drawText(part2, textX + w1, baseline, brandPaint)
    }
}
