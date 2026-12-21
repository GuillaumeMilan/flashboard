package fr.pwall

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.PaintDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.ShapeDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.LinearInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import kotlin.math.roundToInt

/** Les couleurs de l'app. */
object Palette {
    const val BG = 0xFFF5F7F1.toInt()
    const val SURFACE = 0xFFFFFFFF.toInt()
    const val RAISED = 0xFFEAEEE4.toInt()
    const val LINE = 0xFFDCE2D5.toInt()
    const val TEXT = 0xFF14171A.toInt()
    const val MUTED = 0xFF5F6862.toInt()
    const val G1 = 0xFF3FAE5A.toInt()   // vert
    const val G2 = 0xFFA8D435.toInt()   // vert citron
    const val G3 = 0xFFEEE312.toInt()   // jaune
    val GRAD = intArrayOf(G1, G2, G3)
    /** Le même dégradé, plus soutenu, pour rester lisible en texte sur fond clair. */
    val TEXT_GRAD = intArrayOf(0xFF1F9D4C.toInt(), 0xFF6FAE1E.toInt(), 0xFFC9A800.toInt())
    const val ON_GRAD = 0xFF0B0C10.toInt()  // texte et icônes posés sur le dégradé
    const val PRESS = 0x22000000            // onde de pression des boutons
    val STOPS = floatArrayOf(0f, 0.55f, 1f)
}

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

fun Context.dpf(v: Float) = v * resources.displayMetrics.density

fun Context.label(text: String, sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
    this.text = text
    textSize = sp
    setTextColor(color)
    typeface = Typeface.create("sans-serif-medium", if (bold) Typeface.BOLD else Typeface.NORMAL)
}

fun shape(fill: Int, radius: Float = 0f, oval: Boolean = false, stroke: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply {
    this.shape = if (oval) GradientDrawable.OVAL else GradientDrawable.RECTANGLE
    cornerRadius = radius
    setColor(fill)
    if (stroke > 0) setStroke(stroke, strokeColor)
}

/** Fond avec effet d'onde, rogné par un masque de même forme. */
fun ripple(content: Drawable, radius: Float, oval: Boolean = false) =
    RippleDrawable(ColorStateList.valueOf(Palette.PRESS), content, shape(Color.WHITE, radius, oval))

/** Une ligne de menu : son icône, son titre et ce à quoi elle sert. */
class MenuAction(val icon: Int, val title: String, val detail: String, val run: () -> Unit)

/** Menu de l'application : une carte déroulée sous `anchor`, alignée sur son bord droit. */
fun actionMenu(anchor: View, actions: List<MenuAction>) {
    val ctx = anchor.context
    val popup = PopupWindow(ctx)
    popup.contentView = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(ctx.dp(6), ctx.dp(6), ctx.dp(6), ctx.dp(6))
        for (a in actions) addView(LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = ripple(shape(Color.TRANSPARENT, ctx.dpf(14f)), ctx.dpf(14f))
            setPadding(ctx.dp(8), ctx.dp(8), ctx.dp(14), ctx.dp(8))
            addView(ImageView(ctx).apply {
                setImageResource(a.icon)
                imageTintList = ColorStateList.valueOf(Palette.TEXT)
                background = shape(Palette.RAISED, oval = true)
                setPadding(ctx.dp(10), ctx.dp(10), ctx.dp(10), ctx.dp(10))
            }, LinearLayout.LayoutParams(ctx.dp(44), ctx.dp(44)))
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(ctx.label(a.title, 15f, Palette.TEXT))
                addView(ctx.label(a.detail, 12f, Palette.MUTED))
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = ctx.dp(12) })
            setOnClickListener {
                popup.dismiss()
                a.run()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    // Le fond est celui de la fenêtre : c'est son contour arrondi qui porte l'ombre.
    popup.setBackgroundDrawable(shape(Palette.SURFACE, ctx.dpf(20f), stroke = ctx.dp(1), strokeColor = Palette.LINE))
    popup.elevation = ctx.dpf(12f)
    popup.width = ctx.dp(272)
    popup.height = WRAP_CONTENT
    popup.isFocusable = true
    popup.showAsDropDown(anchor, 0, ctx.dp(4), Gravity.END)
}

/** Fond en dégradé vert, vert citron, jaune, de gauche à droite. */
fun gradientFill(radius: Float) = PaintDrawable().apply {
    setCornerRadius(radius)
    shaderFactory = object : ShapeDrawable.ShaderFactory() {
        override fun resize(width: Int, height: Int): Shader =
            LinearGradient(0f, 0f, width.toFloat(), 0f, Palette.GRAD, Palette.STOPS, Shader.TileMode.CLAMP)
    }
}

/** Texte rempli par le dégradé de la marque ; à appeler une fois le texte, la taille et la police fixés. */
fun TextView.gradientText() {
    paint.shader = LinearGradient(0f, 0f, paint.measureText(text.toString()), 0f, Palette.TEXT_GRAD, Palette.STOPS, Shader.TileMode.CLAMP)
}

/**
 * Pastille de couleur qui brille : un cœur et son halo. Le halo tient dans les limites (la vue est
 * `HALO` fois plus large que le cœur) : ce qui est dessiné hors des limites d'une vue peut être rogné.
 */
class DotDrawable(private val color: Int) : Drawable() {
    private val core = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = this@DotDrawable.color }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onBoundsChange(b: Rect) {
        val rgb = color and 0xFFFFFF
        halo.shader = RadialGradient(
            b.exactCenterX(), b.exactCenterY(), b.width() / 2f,
            intArrayOf(0x90000000.toInt() or rgb, 0x90000000.toInt() or rgb, rgb), floatArrayOf(0f, 1f / HALO, 1f), Shader.TileMode.CLAMP,
        )
    }

    override fun draw(c: Canvas) {
        val r = bounds.width() / 2f
        c.drawCircle(bounds.exactCenterX(), bounds.exactCenterY(), r, halo)
        c.drawCircle(bounds.exactCenterX(), bounds.exactCenterY(), r / HALO, core)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        const val HALO = 2.6f
    }
}

/**
 * Une lueur douce autour d'un rectangle arrondi : des couches élargies de plus en plus pâles, décalées vers le bas.
 * Le rectangle est en retrait de `spread` (et de `dy` de plus en bas) dans les limites, pour que la lueur y tienne.
 */
class GlowDrawable(private val color: Int, private val spread: Float, private val dy: Float, private val radius: Float) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(c: Canvas) {
        val b = bounds
        paint.color = (color and 0xFFFFFF) or (0x0B shl 24)
        for (i in LAYERS downTo 1) {
            val e = spread * (LAYERS - i) / LAYERS
            c.drawRoundRect(b.left + e, b.top + e + dy, b.right - e, b.bottom - e, radius + spread - e, radius + spread - e, paint)
        }
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        const val LAYERS = 8
    }
}

/** Fond de l'accueil : trois halos colorés flous qui dérivent lentement (RadialGradient, sans allocation par image). */
class OrbsView(ctx: Context) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private val radius = 230f * d
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shaders = Palette.GRAD.map { c ->
        val rgb = c and 0xFFFFFF
        RadialGradient(0f, 0f, radius, intArrayOf(0x80000000.toInt() or rgb, 0x40000000 or rgb, rgb), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
    }
    private val alphas = floatArrayOf(1f, 1f, 0.8f)
    private val centres = FloatArray(6)
    private var fraction = 0f
    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 9000
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { fraction = it.animatedFraction; invalidate() }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && isAttachedToWindow && windowVisibility == VISIBLE) animator.start() else animator.cancel()
    }

    // Activité arrêtée : la fenêtre n'est plus visible, l'animation s'arrête avec elle.
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && this.visibility == VISIBLE && isAttachedToWindow) animator.start() else animator.cancel()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (visibility == VISIBLE && windowVisibility == VISIBLE) animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        centres[0] = 50f * d; centres[1] = 110f * d
        centres[2] = w; centres[3] = 390f * d
        centres[4] = 110f * d; centres[5] = h - 50f * d
        for (i in 0..2) {
            val q = (fraction + i / 3f) % 1f
            val s = if (q < 0.5f) 2 * q else 2 - 2 * q
            val e = s * s * (3 - 2 * s)
            c.save()
            c.translate(centres[2 * i] + 40f * d * e, centres[2 * i + 1] + 30f * d * e)
            c.scale(1f + 0.15f * e, 1f + 0.15f * e)
            paint.shader = shaders[i]
            paint.alpha = (255 * alphas[i]).roundToInt()
            c.drawCircle(0f, 0f, radius, paint)
            c.restore()
        }
    }
}

/** Filet de 2 dp sous la barre du haut : une bande en dégradé qui défile tant que l'app travaille. */
class BusyBar(ctx: Context) : View(ctx) {
    private val paint = Paint().apply {
        shader = LinearGradient(
            0f, 0f, 1f, 0f,
            intArrayOf(Palette.G1 and 0xFFFFFF, Palette.G1, Palette.G2, Palette.G3, Palette.G3 and 0xFFFFFF), null, Shader.TileMode.CLAMP,
        )
    }
    private var offset = 0f
    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1100
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { offset = it.animatedFraction; invalidate() }
    }

    init {
        alpha = 0f
    }

    fun setActive(on: Boolean) {
        if (on) {
            if (!animator.isStarted) animator.start()
            animate().alpha(1f).setDuration(200).withEndAction(null)
        } else {
            animate().alpha(0f).setDuration(200).withEndAction { if (alpha == 0f) animator.cancel() }
        }
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        c.save()
        c.translate(-w / 2 + offset * 2 * w, 0f)
        c.scale(w / 2, 1f)
        c.drawRect(0f, 0f, 1f, height.toFloat(), paint)
        c.restore()
    }
}
