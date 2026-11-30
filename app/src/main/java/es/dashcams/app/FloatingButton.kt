package es.dashcams.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
import androidx.core.content.ContextCompat
import kotlin.math.abs

/**
 * Botón flotante con el escudo que aparece encima de otras apps mientras se graba en segundo plano.
 *  - Tocar: guarda un clip de evento.
 *  - Mantener pulsado: vuelve a la app.
 *  - Arrastrar: lo mueves donde no moleste (se recuerda la posición). Al arrastrar sale una X
 *    abajo: si lo sueltas encima, el botón se quita (vuelve la próxima vez que salgas de la app).
 * Necesita el permiso "Mostrar sobre otras apps".
 */
object FloatingButton {

    private var view: View? = null
    /** La X de abajo para quitar el botón (solo se ve mientras se arrastra). */
    private var target: View? = null
    private var targetRing: GradientDrawable? = null
    private val handler = Handler(Looper.getMainLooper())

    fun canShow(context: Context): Boolean = Settings.canDrawOverlays(context)

    val isShowing: Boolean get() = view != null

    @SuppressLint("ClickableViewAccessibility")
    fun show(context: Context) {
        if (view != null || !canShow(context)) return
        val app = context.applicationContext
        val wm = app.getSystemService(WindowManager::class.java) ?: return
        val dp = app.resources.displayMetrics.density
        val size = (64 * dp).toInt()
        val prefs = app.getSharedPreferences("ajustes", Context.MODE_PRIVATE)

        val ring = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xE612132A.toInt())
            setStroke((3 * dp).toInt(), ContextCompat.getColor(app, R.color.rojo_rec))
        }
        val root = FrameLayout(app).apply {
            background = ring
            elevation = 8 * dp
            contentDescription = app.getString(R.string.notif_save)
        }
        val icon = ImageView(app).apply {
            setImageResource(AppIcons.current(app).shield)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val pad = (12 * dp).toInt()
        root.addView(icon, FrameLayout.LayoutParams(size - 2 * pad, size - 2 * pad, Gravity.CENTER))

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            size, size, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt(KEY_X, (16 * dp).toInt())
            y = prefs.getInt(KEY_Y, (160 * dp).toInt())
        }
        // La posición guardada puede ser de otra orientación o de otra pantalla: siempre dentro
        clamp(app, wm, params, size)

        val slop = ViewConfiguration.get(app).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var longPressed = false
        var overTarget = false
        val longPress = Runnable {
            longPressed = true
            openApp(app)
        }

        root.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                    longPressed = false
                    handler.postDelayed(longPress, LONG_PRESS_MS)
                    v.animate().scaleX(0.9f).scaleY(0.9f).setDuration(80).start()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                        dragging = true
                        handler.removeCallbacks(longPress)
                        showTarget(app, wm)
                    }
                    if (dragging) {
                        params.x = startX + dx.toInt()
                        params.y = startY + dy.toInt()
                        clamp(app, wm, params, size)
                        try {
                            wm.updateViewLayout(v, params)
                        } catch (ignored: Exception) {
                        }
                        val near = isOverTarget(e.rawX, e.rawY, dp)
                        if (near != overTarget) {
                            overTarget = near
                            highlightTarget(app, near, dp)
                            v.animate().alpha(if (near) 0.6f else 1f).setDuration(120).start()
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPress)
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                    if (dragging && overTarget && e.actionMasked == MotionEvent.ACTION_UP) {
                        // Soltado encima de la X: se quita (la posición guardada no cambia)
                        hideTarget(app)
                        v.animate().scaleX(0f).scaleY(0f).alpha(0f).setDuration(180)
                            .withEndAction { hide(app) }.start()
                        Toast.makeText(app, app.getString(R.string.bubble_removed), Toast.LENGTH_SHORT).show()
                        return@setOnTouchListener true
                    }
                    hideTarget(app)
                    overTarget = false
                    v.alpha = 1f
                    if (dragging) {
                        prefs.edit().putInt(KEY_X, params.x).putInt(KEY_Y, params.y).apply()
                    } else if (!longPressed && e.actionMasked == MotionEvent.ACTION_UP) {
                        save(app, v, ring)
                    }
                }
            }
            true
        }

        try {
            wm.addView(root, params)
            view = root
        } catch (e: Exception) {
            view = null
        }
        // Al girar la pantalla (p. ej. el navegador en vertical) se vuelve a meter dentro
        root.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val before = params.x to params.y
            clamp(app, wm, params, size)
            if (before != (params.x to params.y)) {
                try {
                    wm.updateViewLayout(v, params)
                } catch (ignored: Exception) {
                }
            }
        }
    }

    /** Mantiene el botón entero dentro de la pantalla. */
    private fun clamp(context: Context, wm: WindowManager, params: WindowManager.LayoutParams, size: Int) {
        val (w, h) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = context.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
        if (w <= size || h <= size) return
        params.x = params.x.coerceIn(0, w - size)
        params.y = params.y.coerceIn(0, h - size)
    }

    fun hide(context: Context) {
        hideTarget(context)
        val v = view ?: return
        view = null
        handler.removeCallbacksAndMessages(null)
        try {
            context.applicationContext.getSystemService(WindowManager::class.java)?.removeView(v)
        } catch (ignored: Exception) {
        }
    }

    /** Círculo con una X abajo en el centro de la pantalla, que entra desde abajo. */
    private fun showTarget(app: Context, wm: WindowManager) {
        if (target != null) return
        val dp = app.resources.displayMetrics.density
        val size = (64 * dp).toInt()
        val ring = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xE612132A.toInt())
            setStroke((2 * dp).toInt(), 0xCCFFFFFF.toInt())
        }
        val box = FrameLayout(app).apply {
            background = ring
            elevation = 6 * dp
        }
        val icon = ImageView(app).apply { setImageResource(R.drawable.ic_close) }
        val pad = (18 * dp).toInt()
        box.addView(icon, FrameLayout.LayoutParams(size - 2 * pad, size - 2 * pad, Gravity.CENTER))
        val params = WindowManager.LayoutParams(
            size, size, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (56 * dp).toInt()
        }
        try {
            wm.addView(box, params)
            target = box
            targetRing = ring
            box.alpha = 0f
            box.translationY = 40 * dp
            box.animate().alpha(1f).translationY(0f).setDuration(180).start()
        } catch (e: Exception) {
            target = null
            targetRing = null
        }
    }

    private fun hideTarget(context: Context) {
        val t = target ?: return
        target = null
        targetRing = null
        try {
            context.applicationContext.getSystemService(WindowManager::class.java)?.removeView(t)
        } catch (ignored: Exception) {
        }
    }

    /** El dedo está cerca de la X (a menos de 80 dp de su centro). */
    private fun isOverTarget(rawX: Float, rawY: Float, dp: Float): Boolean {
        val t = target ?: return false
        if (t.width == 0) return false
        val loc = IntArray(2)
        t.getLocationOnScreen(loc)
        val cx = loc[0] + t.width / 2f
        val cy = loc[1] + t.height / 2f
        val dx = rawX - cx
        val dy = rawY - cy
        return dx * dx + dy * dy < (80 * dp) * (80 * dp)
    }

    /** Encima de la X: se agranda y se pone roja. */
    private fun highlightTarget(context: Context, on: Boolean, dp: Float) {
        val t = target ?: return
        val ring = targetRing ?: return
        if (on) {
            ring.setColor(ContextCompat.getColor(context, R.color.rojo_rec))
            ring.setStroke((2 * dp).toInt(), 0xFFFFFFFF.toInt())
        } else {
            ring.setColor(0xE612132A.toInt())
            ring.setStroke((2 * dp).toInt(), 0xCCFFFFFF.toInt())
        }
        t.animate().scaleX(if (on) 1.25f else 1f).scaleY(if (on) 1.25f else 1f).setDuration(120).start()
    }

    private fun overlayType(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    } else {
        @Suppress("DEPRECATION")
        WindowManager.LayoutParams.TYPE_PHONE
    }

    private fun save(context: Context, v: View, ring: GradientDrawable) {
        val controls = RecordingService.controls
        if (controls == null) {
            openApp(context)
            return
        }
        controls.onSaveRequested()
        // Destello verde para confirmar, además del pitido
        val dp = context.resources.displayMetrics.density
        ring.setStroke((4 * dp).toInt(), ContextCompat.getColor(context, R.color.verde_ok))
        v.animate().scaleX(1.15f).scaleY(1.15f).setDuration(120).withEndAction {
            v.animate().scaleX(1f).scaleY(1f).setDuration(160).start()
        }.start()
        handler.postDelayed({
            ring.setStroke((3 * dp).toInt(), ContextCompat.getColor(context, R.color.rojo_rec))
        }, 1500)
        Toast.makeText(context, context.getString(R.string.saved_chip_title), Toast.LENGTH_SHORT).show()
    }

    private fun openApp(context: Context) {
        context.startActivity(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
    }

    private const val KEY_X = "boton_flotante_x"
    private const val KEY_Y = "boton_flotante_y"
    private const val LONG_PRESS_MS = 600L
}
