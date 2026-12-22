package fr.pwall

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable

/*
 * Le dessin du curseur : une piste épaisse coupée en deux autour d'une poignée en barre, qui s'affine quand on la tient.
 */

/** La piste : la partie parcourue en dégradé, le reste en `RAISED`. `level` (0 à 10 000) est fixé par le `SeekBar`. */
class SliderTrack(ctx: Context) : Drawable() {
    private val height = ctx.dpf(Dim.SLIDER_TRACK.toFloat())
    private val gap = ctx.dpf(8f)   // du centre de la poignée : sa demi-largeur et 6 dp
    private val outer = ctx.dpf(Dim.R_S)
    private val inner = ctx.dpf(2f)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val path = Path()
    private var gradient: Shader? = null

    override fun onBoundsChange(b: android.graphics.Rect) {
        gradient = LinearGradient(b.left.toFloat(), 0f, b.right.toFloat(), 0f, Palette.GRAD, Palette.STOPS, Shader.TileMode.CLAMP)
    }

    override fun onLevelChange(level: Int): Boolean {
        invalidateSelf()
        return true
    }

    override fun draw(c: Canvas) {
        val x = bounds.left + bounds.width() * level / 10_000f
        paint.shader = gradient
        paint.color = Palette.G1
        part(c, bounds.left - gap + inner, x - gap, outer, inner)
        paint.shader = null
        paint.color = Palette.RAISED
        part(c, x + gap, bounds.right + gap - inner, inner, outer)
    }

    private fun part(c: Canvas, from: Float, to: Float, left: Float, right: Float) {
        if (to <= from) return
        rect.set(from, bounds.exactCenterY() - height / 2, to, bounds.exactCenterY() + height / 2)
        path.rewind()
        path.addRoundRect(rect, floatArrayOf(left, left, right, right, right, right, left, left), Path.Direction.CW)
        c.drawPath(path, paint)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** La poignée : une barre de 4 × 44, de 2 quand on la tient. */
class SliderHandle(private val ctx: Context) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.TEXT }
    private var held = false

    override fun getIntrinsicWidth() = ctx.dp(4)
    override fun getIntrinsicHeight() = ctx.dp(Dim.SLIDER_HANDLE_H)
    override fun isStateful() = true

    override fun onStateChange(state: IntArray): Boolean {
        val pressed = android.R.attr.state_pressed in state
        if (pressed == held) return false
        held = pressed
        invalidateSelf()
        return true
    }

    override fun draw(c: Canvas) {
        val half = ctx.dpf(if (held) 1f else 2f)
        val x = bounds.exactCenterX()
        c.drawRoundRect(x - half, bounds.top.toFloat(), x + half, bounds.bottom.toFloat(), half, half, paint)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
