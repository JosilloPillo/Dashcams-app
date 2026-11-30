package es.dashcams.app

import android.os.Bundle
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import es.dashcams.app.databinding.ActivitySettingsBinding
import es.dashcams.app.databinding.SheetSettingsBinding

/**
 * Pantalla de Ajustes, en vertical (antes era una hoja dentro de la pantalla de grabación, en
 * horizontal). La grabación sigue mientras está abierta. El estado y la lógica de los ajustes
 * siguen en MainActivity (cámara, voz, GPS…); esta pantalla solo los enseña.
 */
class SettingsActivity : AppCompatActivity() {

    private var content: SheetSettingsBinding? = null

    private val permissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            MainActivity.instance?.onPermissionsResult()
        }

    fun askPermissions(list: Array<String>) = permissions.launch(list)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val main = MainActivity.instance
        if (main == null || main.isFinishing || main.isDestroyed) {
            finish()
            return
        }
        val binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.btnBack.setOnClickListener { finish() }

        val s = SheetSettingsBinding.inflate(layoutInflater, binding.container, false)
        binding.container.addView(
            s.root,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        content = s
        // Las explicaciones, plegadas detrás de un «?» junto a cada título
        (s.root.getChildAt(0) as? android.widget.LinearLayout)?.let { Help.setup(it) }
        main.bindSettings(this, s)
    }

    override fun onResume() {
        super.onResume()
        MainActivity.instance?.refreshSettingsScreen()
    }

    override fun onDestroy() {
        MainActivity.instance?.unbindSettings(this)
        content = null
        super.onDestroy()
    }
}
