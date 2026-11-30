package es.dashcams.app

import android.app.Activity
import android.app.Application
import android.os.Bundle

/**
 * Sabe si alguna pantalla de la app está a la vista. Sirve para sacar el botón flotante al salir de
 * la app desde cualquier pantalla (Clips, Ajustes, el reproductor…), no solo desde la de grabación.
 */
object AppVisibility : Application.ActivityLifecycleCallbacks {

    private var installed = false
    private var started = 0

    /** true: la app ha pasado a estar a la vista; false: ha quedado entera en segundo plano. */
    var listener: ((visible: Boolean) -> Unit)? = null

    val isVisible: Boolean get() = started > 0

    fun install(app: Application) {
        if (installed) return
        installed = true
        app.registerActivityLifecycleCallbacks(this)
    }

    override fun onActivityStarted(activity: Activity) {
        started++
        if (started == 1) listener?.invoke(true)
    }

    override fun onActivityStopped(activity: Activity) {
        started = (started - 1).coerceAtLeast(0)
        if (started == 0) listener?.invoke(false)
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityResumed(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}
