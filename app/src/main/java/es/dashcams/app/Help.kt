package es.dashcams.app

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.isVisible

/**
 * Textos de ayuda plegados: junto a cada título hay un botón «?» y las explicaciones solo se ven
 * al pulsarlo. Los avisos que importan (falta un permiso, algo ha fallado…) se ven siempre:
 * se marcan con [setAlert].
 *
 * En un layout: el título lleva android:tag="section" y cada explicación android:tag="help"
 * (puede ir dentro de una tarjeta que siga al título).
 */
object Help {

    private const val TAG_SECTION = "section"
    private const val TAG_HELP = "help"

    private class Group(val button: TextView, val notes: MutableList<View> = mutableListOf()) {
        var open = false
    }

    /** Botones «?» creados por [setup] y su grupo (para quitar los que no tienen nada que explicar). */
    private val groups = java.util.WeakHashMap<TextView, Group>()

    /** Recorre una columna: pone un «?» a cada título y esconde las explicaciones que le siguen. */
    fun setup(column: LinearLayout) {
        val ctx = column.context
        var group: Group? = null
        var i = 0
        while (i < column.childCount) {
            val v = column.getChildAt(i)
            when (v.tag) {
                TAG_SECTION -> {
                    val lp = v.layoutParams as? ViewGroup.MarginLayoutParams
                    val top = lp?.topMargin ?: 0
                    val bottom = lp?.bottomMargin ?: 0
                    column.removeViewAt(i)
                    val row = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    row.addView(v, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ))
                    val g = Group(button(ctx))
                    groups[g.button] = g
                    row.addView(g.button, buttonParams(ctx))
                    g.button.setOnClickListener { toggle(g) }
                    column.addView(row, i, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = top
                        bottomMargin = bottom
                    })
                    group = g
                }
                else -> group?.let { g -> collect(v, g) }
            }
            i++
        }
        // Un «?» sin nada que explicar no hace nada: fuera
        hideEmpty(column)
    }

    private fun hideEmpty(view: View) {
        if (view is TextView && view.text == "?" && view.getTag(R.id.help_group) == null) {
            val g = groups[view]
            if (g != null && g.notes.isEmpty()) view.visibility = View.GONE
        }
        if (view is ViewGroup) for (k in 0 until view.childCount) hideEmpty(view.getChildAt(k))
    }

    /** Las explicaciones pueden estar dentro de una tarjeta: se buscan en todo lo que cuelga de [v]. */
    private fun collect(v: View, g: Group) {
        if (v.tag == TAG_HELP) {
            g.notes += v
            v.setTag(R.id.help_group, g)
            update(v)
            return
        }
        if (v is ViewGroup) for (k in 0 until v.childCount) collect(v.getChildAt(k), g)
    }

    /** Une un botón «?» ya puesto en un layout con sus explicaciones (pantallas sin [setup]). */
    fun attach(button: TextView, vararg notes: View) {
        val g = Group(button)
        notes.forEach {
            g.notes += it
            it.setTag(R.id.help_group, g)
            update(it)
        }
        style(g)
        button.setOnClickListener { toggle(g) }
    }

    /** Un aviso importante se ve aunque la ayuda esté plegada. */
    fun setAlert(note: View, alert: Boolean) {
        note.setTag(R.id.help_alert, alert)
        update(note)
    }

    private fun toggle(g: Group) {
        g.open = !g.open
        style(g)
        g.notes.forEach { update(it) }
        Brand.bump(g.button)
    }

    private fun update(note: View) {
        val g = note.getTag(R.id.help_group) as? Group ?: return
        val alert = note.getTag(R.id.help_alert) == true
        note.isVisible = g.open || alert
    }

    private fun style(g: Group) {
        val ctx = g.button.context
        g.button.setBackgroundResource(if (g.open) R.drawable.bg_tab_selected else R.drawable.bg_pill_button)
        g.button.setTextColor(
            if (g.open) ContextCompat.getColor(ctx, R.color.azul_marino) else ContextCompat.getColor(ctx, android.R.color.white)
        )
    }

    private fun button(ctx: Context): TextView = TextView(ctx).apply {
        text = "?"
        gravity = Gravity.CENTER
        textSize = 15f
        typeface = ResourcesCompat.getFont(ctx, R.font.barlow_condensed_bold)
        contentDescription = ctx.getString(R.string.help)
        isClickable = true
        isFocusable = true
        setBackgroundResource(R.drawable.bg_pill_button)
        setTextColor(ContextCompat.getColor(ctx, android.R.color.white))
    }

    private fun buttonParams(ctx: Context): LinearLayout.LayoutParams {
        val dp = ctx.resources.displayMetrics.density
        return LinearLayout.LayoutParams((28 * dp).toInt(), (28 * dp).toInt()).apply {
            marginStart = (10 * dp).toInt()
        }
    }
}
