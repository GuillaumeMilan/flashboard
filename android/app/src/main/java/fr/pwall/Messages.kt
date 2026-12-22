package fr.pwall

import android.app.Dialog
import android.content.Context
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.LinearLayout

/** La barre de message, hors de l'éditeur (dans l'éditeur, les messages passent par la ligne d'indication). */
class MessageBar(ctx: Context) : LinearLayout(ctx) {
    private val label = ctx.label("", Type.LABEL, Palette.TEXT)
    private val dismiss = Runnable { hide() }

    init {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = ctx.dp(Dim.SNACK_H)
        background = shape(Palette.SURFACE, ctx.dpf(Dim.R_S), stroke = ctx.dp(Dim.STROKE_LINE), strokeColor = Palette.LINE)
        elevation = ctx.dpf(Dim.ELEV_FLOAT)
        setPadding(ctx.dp(Dim.S4), ctx.dp(Dim.S2), ctx.dp(Dim.S4), ctx.dp(Dim.S2))
        visibility = View.GONE
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        addView(label, LayoutParams(0, WRAP_CONTENT, 1f))
    }

    fun show(text: String) {
        removeCallbacks(dismiss)
        label.text = text
        visibility = View.VISIBLE
        alpha = 0f
        translationY = context.dpf(Dim.SNACK_H.toFloat())
        animate().alpha(1f).translationY(0f).setDuration(Motion.BASE).withEndAction(null)
        postDelayed(dismiss, Motion.MESSAGE)
    }

    fun hide() {
        removeCallbacks(dismiss)
        animate().alpha(0f).setDuration(Motion.BASE).withEndAction { visibility = View.GONE }
    }
}

class DialogAction(val label: String, val color: Int = Palette.TEXT, val run: () -> Unit = {})

/**
 * Dialogue de confirmation : titre, texte, boutons texte à droite, l'action qui confirme en dernier.
 * À partir de trois actions les boutons sont empilés : leurs libellés ne tiennent pas sur une ligne.
 */
fun Context.confirm(title: String, message: String, vararg actions: DialogAction) {
    val dialog = Dialog(this)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val stacked = actions.size > 2
    val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        clipToPadding = false   // les boutons débordent de leur marge intérieure dans celle du dialogue
        setPadding(dp(Dim.DIALOG_PAD), dp(Dim.DIALOG_PAD), dp(Dim.DIALOG_PAD), dp(Dim.DIALOG_PAD))
        addView(label(title, Type.TITLE, Palette.TEXT, bold = true).apply { letterSpacing = -0.01f })
        addView(label(message, Type.LABEL, Palette.MUTED), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(Dim.DIALOG_GAP) })
        addView(LinearLayout(context).apply {
            orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.END
            for ((i, a) in actions.withIndex()) addView(
                textButton(a.label, a.color) { dialog.dismiss(); a.run() },
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { if (!stacked && i > 0) marginStart = dp(Dim.S2) },
            )
            // La marge intérieure des boutons texte aligne leur libellé sur le bord du texte.
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(Dim.DIALOG_PAD)
            marginEnd = -dp(Dim.S3)
        })
    }
    val width = (resources.displayMetrics.widthPixels - dp(2 * Dim.S8)).coerceIn(dp(280), dp(560))
    dialog.setContentView(content, ViewGroup.LayoutParams(width, WRAP_CONTENT))
    dialog.window?.apply {
        // Le retrait nul remplace celui du thème ; le contour arrondi du fond porte l'ombre.
        setBackgroundDrawable(InsetDrawable(shape(Palette.SURFACE, dpf(Dim.R_L)), 0))
        setElevation(dpf(Dim.ELEV_FLOAT))
        setDimAmount(Palette.SCRIM)
        setLayout(width, WRAP_CONTENT)
    }
    dialog.show()
}
