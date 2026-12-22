package fr.pwall

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** Les constantes des effets (dp pour les tailles, secondes pour les durées). */
object Fx {
    const val MESH_COLS = 24
    const val MESH_ROWS = 32
    const val OVERLAP_DP = 24f           // le panneau du bas recouvre la scène de 24 dp

    // Prises
    const val VEIL = Palette.VEIL
    const val VEIL_FADE_S = Motion.BASE / 1000f   // voile qui s'efface ou revient en passant en lecture
    const val FILL_ALPHA = 0.19f
    const val HALO_WIDTH = 6f
    const val HALO_COLOR = 0x99000000.toInt()
    const val HALO_SEL_WIDTH = 8f
    const val HALO_SEL_COLOR = 0xFFFFFFFF.toInt()
    const val STROKE_WIDTH = 3.5f
    const val DRAW_IN_S = Motion.BASE / 1000f

    // Dépliage de la photo
    const val UNFOLD_S = 1.1f
    const val FLAG_AMP = 0.035f          // amplitude de départ, × petit côté
    const val FLAG_WAVES = 1.6f          // nombre d'ondes sur la largeur
    const val FLAG_TILT = 0.5f           // déphasage du haut vers le bas, en tours
    const val FLAG_HZ = 1.4f             // défilement, tours/s
    const val FLAG_SHADOW = 0.30f
    const val FLAG_LIGHT = 0.14f
    const val UNFOLD_BUSY_S = 1.2f

    // Onde de tissu
    // Onde de tissu : large, lente et peu ample
    const val RIPPLE_S = 1.4f
    const val RIPPLE_SPEED = 0.65f
    const val RIPPLE_AMP = 0.009f
    const val RIPPLE_LAMBDA = 0.21f
    const val RIPPLE_SIGMA = 0.17f
    const val RIPPLE_TRAIL = 1.4f        // le paquet d'ondes est plus long derrière le front
    const val RIPPLE_SHADOW = 0.12f
    const val RIPPLE_LIGHT = 0.10f

    // Particules d'analyse, reflet, anneau
    const val BUSY_COUNT = 42
    val BUSY_RADIUS = 1f..2.4f
    val BUSY_LIFE = 1.4f..2.8f
    val BUSY_RISE = 12f..34f
    const val BUSY_SWAY = 10f
    val ORBIT_RADIUS = 18f..74f
    val ORBIT_SPEED = 1.6f..3.4f
    const val RING_RADIUS = 20f
    const val RING_WIDTH = 3f
    const val SHEEN_S = 1.7f
    const val SHEEN_ALPHA = 0.16f
    const val SHEEN_WIDTH = 0.45f

    // Gerbe
    const val BURST_COUNT = 28
    val BURST_SPEED = 40f..130f
    val BURST_LIFE = 0.45f..0.75f
    val BURST_RADIUS = 0.9f..2.1f
    const val BURST_DRAG = 2.6f
    const val BURST_WHITE = 0.25f
}

fun easeOut(t: Float): Float {
    val k = 1f - t.coerceIn(0f, 1f)
    return 1f - k * k * k
}

fun rnd(r: ClosedFloatingPointRange<Float>) = r.start + Random.nextFloat() * (r.endInclusive - r.start)

/** Particules lumineuses (dérive, orbite, gerbe) dans des tableaux préalloués ; positions en px écran. */
class Particles(private val density: Float) {
    private val n = 160
    private val x = FloatArray(n)
    private val y = FloatArray(n)
    private val vx = FloatArray(n)
    private val vy = FloatArray(n)
    private val r = FloatArray(n)
    private val age = FloatArray(n)
    private val life = FloatArray(n)
    private val a = FloatArray(n)
    private val w = FloatArray(n)
    private val kind = IntArray(n)  // 0 libre, 1 dérive, 2 orbite, 3 gerbe
    private val color = IntArray(n)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD) }

    fun any(): Boolean {
        for (k in kind) if (k != 0) return true
        return false
    }

    fun clear() = kind.fill(0)

    private fun free(): Int {
        for (i in 0 until n) if (kind[i] == 0) return i
        return -1
    }

    private fun drifting(): Int {
        var c = 0
        for (k in kind) if (k == 1 || k == 2) c++
        return c
    }

    /** Une particule de gerbe, partie de (sx, sy) à la vitesse (dx, dy) en px/s. */
    fun emit(sx: Float, sy: Float, dx: Float, dy: Float, rgb: Int) {
        val i = free()
        if (i < 0) return
        kind[i] = 3; x[i] = sx; y[i] = sy; vx[i] = dx; vy[i] = dy
        r[i] = rnd(Fx.BURST_RADIUS) * density; age[i] = 0f; life[i] = rnd(Fx.BURST_LIFE); color[i] = rgb
    }

    private fun spawnBusy(area: RectF, orbit: Boolean) {
        val i = free()
        if (i < 0) return
        r[i] = rnd(Fx.BUSY_RADIUS) * density
        age[i] = 0f
        life[i] = rnd(Fx.BUSY_LIFE)
        color[i] = Palette.GRAD[Random.nextInt(3)]
        if (orbit) {
            kind[i] = 2; a[i] = rnd(0f..6.283f); w[i] = rnd(Fx.ORBIT_SPEED) * (if (Random.nextBoolean()) -1 else 1)
            vx[i] = rnd(Fx.ORBIT_RADIUS) * density; life[i] *= 0.6f
        } else {
            kind[i] = 1; x[i] = rnd(area.left..area.right); y[i] = rnd((area.top + area.height() * 0.15f)..area.bottom)
            vy[i] = -rnd(Fx.BUSY_RISE) * density; a[i] = rnd(0f..6.283f)
        }
    }

    /** `area` : où naissent les particules de dérive ; (ax, ay) : le point analysé en px écran, si `orbit`. */
    fun step(dt: Float, busy: Boolean, area: RectF, orbit: Boolean, ax: Float, ay: Float) {
        if (busy && !area.isEmpty) {
            var need = Fx.BUSY_COUNT - drifting()
            while (need-- > 0 && Random.nextFloat() < 0.35f) spawnBusy(area, orbit)
        }
        for (i in 0 until n) {
            val k = kind[i]
            if (k == 0) continue
            age[i] += dt
            if (age[i] >= life[i]) { kind[i] = 0; continue }
            when (k) {
                1 -> {
                    y[i] += vy[i] * dt
                    a[i] += dt * 1.7f
                    x[i] += kotlin.math.cos(a[i]) * Fx.BUSY_SWAY * density * dt
                }
                2 -> {
                    if (!orbit) { kind[i] = 0; continue }
                    a[i] += w[i] * dt
                    vx[i] *= exp(-0.5f * dt)
                    x[i] = ax + kotlin.math.cos(a[i]) * vx[i]
                    y[i] = ay + sin(a[i]) * vx[i] * 0.8f
                }
                else -> {
                    val drag = exp(-Fx.BURST_DRAG * dt)
                    vx[i] *= drag; vy[i] *= drag
                    x[i] += vx[i] * dt; y[i] += vy[i] * dt
                }
            }
        }
    }

    /** Trois disques pleins superposés en mélange additif : deux halos et un cœur. */
    fun draw(c: Canvas) {
        for (i in 0 until n) {
            if (kind[i] == 0) continue
            val t = age[i] / life[i]
            val burst = kind[i] == 3
            val alpha = if (burst) 1f - t * t else sin(Math.PI.toFloat() * t)
            val radius = r[i] * (if (burst) 1f - 0.5f * t else 1f)
            val rgb = color[i] and 0xFFFFFF
            paint.color = rgb or ((0.10f * alpha * 255).roundToInt().coerceIn(0, 255) shl 24)
            c.drawCircle(x[i], y[i], radius * 3.2f, paint)
            paint.color = rgb or ((0.20f * alpha * 255).roundToInt().coerceIn(0, 255) shl 24)
            c.drawCircle(x[i], y[i], radius * 1.8f, paint)
            paint.color = rgb or ((0.90f * alpha * 255).roundToInt().coerceIn(0, 255) shl 24)
            c.drawCircle(x[i], y[i], radius, paint)
        }
    }
}

/** La photo en tissu : dépliage à l'arrivée et ondes au toucher, par grille de sommets (drawBitmapMesh). */
class Cloth(private val density: Float) {
    private val cols = Fx.MESH_COLS
    private val rows = Fx.MESH_ROWS
    private val verts = FloatArray((cols + 1) * (rows + 1) * 2)
    private var unfoldStart = -1f
    private val rx = FloatArray(MAX_RIPPLES)
    private val ry = FloatArray(MAX_RIPPLES)
    private val rt = FloatArray(MAX_RIPPLES)
    private val sx = FloatArray(MAX_RIPPLES)
    private val sy = FloatArray(MAX_RIPPLES)
    private var count = 0
    private var ox = 0f
    private var oy = 0f
    private var fw = 0f
    private var fh = 0f
    private var side = 1f
    private var now = 0f
    private var alpha = 1f
    private val values = FloatArray(9)
    private val pt = FloatArray(2)

    // Une période d'ombre puis de lumière, répétée le long de l'onde du drapeau.
    private val shade = Paint().apply {
        shader = LinearGradient(
            0f, 0f, 1f, 0f,
            intArrayOf(0, (Fx.FLAG_SHADOW * 255).roundToInt() shl 24, 0x00FFFFFF, ((Fx.FLAG_LIGHT * 255).roundToInt() shl 24) or 0xFFFFFF, 0),
            floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f), Shader.TileMode.REPEAT,
        )
    }
    private val ringPaint = Paint()
    private val ringColors = IntArray(5)
    private val ringStops = FloatArray(5)

    val unfolding get() = unfoldStart >= 0f
    val active get() = unfolding || count > 0

    fun reset() {
        unfoldStart = -1f
        count = 0
    }

    fun unfold(time: Float) {
        unfoldStart = time
    }

    /** Une onde partie du point (x, y) de la photo. */
    fun ripple(x: Float, y: Float, time: Float) {
        if (count == MAX_RIPPLES) {
            for (i in 1 until count) { rx[i - 1] = rx[i]; ry[i - 1] = ry[i]; rt[i - 1] = rt[i] }
            count--
        }
        rx[count] = x; ry[count] = y; rt[count] = time
        count++
    }

    /** Avance l'horloge, retire ce qui est fini et recalcule la place de la photo à l'écran (zoom compris). */
    fun update(time: Float, m: Matrix, pw: Int, ph: Int, viewSide: Float) {
        now = time
        if (unfolding && now - unfoldStart > Fx.UNFOLD_S) unfoldStart = -1f
        var kept = 0
        for (i in 0 until count) {
            if (now - rt[i] >= Fx.RIPPLE_S) continue
            rx[kept] = rx[i]; ry[kept] = ry[i]; rt[kept] = rt[i]
            kept++
        }
        count = kept
        m.getValues(values)
        val s = values[Matrix.MSCALE_X]
        ox = values[Matrix.MTRANS_X]; oy = values[Matrix.MTRANS_Y]
        fw = pw * s; fh = ph * s
        side = max(1f, min(min(fw, fh), viewSide))
        for (i in 0 until count) {
            pt[0] = rx[i]; pt[1] = ry[i]
            m.mapPoints(pt)
            sx[i] = pt[0]; sy[i] = pt[1]
        }
        alpha = if (unfolding) easeOut((now - unfoldStart) / 0.25f) else 1f
    }

    /** Force de l'ondulation du drapeau : 1 à l'arrivée de la photo, 0 une fois posée à plat. */
    private fun fold() = if (unfolding) (1f - (now - unfoldStart) / Fx.UNFOLD_S).coerceIn(0f, 1f).pow(2) else 0f

    /** Photo à plat (simple drawBitmap) ou déformée (sommets du maillage, en coordonnées écran). */
    fun drawPhoto(c: Canvas, bmp: Bitmap, m: Matrix, paint: Paint) {
        paint.alpha = (255 * alpha).roundToInt()
        if (!active) {
            c.save()
            c.concat(m)
            c.drawBitmap(bmp, 0f, 0f, paint)
            c.restore()
        } else {
            fillVertices()
            c.drawBitmapMesh(bmp, cols, rows, verts, 0, null, 0, paint)
        }
        paint.alpha = 255
    }

    private fun fillVertices() {
        val f = fold()
        val cx = ox + fw / 2
        val cy = oy + fh / 2
        val t = now - unfoldStart
        var k = 0
        for (j in 0..rows) {
            val v = j.toFloat() / rows
            for (i in 0..cols) {
                val u = i.toFloat() / cols
                var x = ox + u * fw
                var y = oy + v * fh
                if (unfolding) {
                    val phase = 6.283f * (u * Fx.FLAG_WAVES + v * Fx.FLAG_TILT - t * Fx.FLAG_HZ)
                    val amp = Fx.FLAG_AMP * min(fw, fh) * f * (0.35f + 0.65f * u)
                    y += amp * sin(phase)
                    x += amp * 0.4f * sin(phase + 1.3f)
                    x = cx + (x - cx) * (1f - 0.05f * f)
                    y = cy + (y - cy) * (1f - 0.05f * f)
                }
                for (r in 0 until count) {
                    val age = now - rt[r]
                    val dx = x - sx[r]
                    val dy = y - sy[r]
                    val d = hypot(dx, dy).let { if (it == 0f) 1f else it }
                    val front = Fx.RIPPLE_SPEED * side * age
                    val q = (d - front) / (Fx.RIPPLE_SIGMA * side * (if (d < front) Fx.RIPPLE_TRAIL else 1f))
                    val centre = (d / (0.04f * side)).coerceAtMost(1f)   // pas de pli sous le doigt
                    val amp = Fx.RIPPLE_AMP * side * (1f - age / Fx.RIPPLE_S).pow(2) * exp(-q * q) * centre *
                        sin((d - front) / (Fx.RIPPLE_LAMBDA * side) * 6.283f)
                    x += dx / d * amp
                    y += dy / d * amp
                }
                verts[k++] = x
                verts[k++] = y
            }
        }
    }

    /** Bandes douces d'ombre et de lumière, perpendiculaires à l'onde du drapeau, qui glissent avec elle et s'éteignent. */
    fun foldShading(c: Canvas) {
        if (!unfolding || fw <= 0f || fh <= 0f) return
        val gx = Fx.FLAG_WAVES / fw
        val gy = Fx.FLAG_TILT / fh
        val period = 1f / hypot(gx, gy)                       // longueur d'onde à l'écran
        val reach = hypot(fw, fh) / period + 2f
        shade.alpha = (255 * alpha * fold()).roundToInt()
        c.save()
        c.clipRect(ox, oy, ox + fw, oy + fh)
        c.translate(ox, oy)
        c.rotate(Math.toDegrees(atan2(gy, gx).toDouble()).toFloat())
        c.translate(((now - unfoldStart) * Fx.FLAG_HZ % 1f) * period, 0f)
        c.scale(period, 1f)
        c.drawRect(-reach, -2 * hypot(fw, fh), reach, 2 * hypot(fw, fh), shade)
        c.restore()
    }

    /** Un anneau sombre (creux) suivi d'un anneau clair (crête) sur le front de chaque onde. */
    fun rippleShading(c: Canvas) {
        if (count == 0) return
        c.save()
        c.clipRect(ox, oy, ox + fw, oy + fh)
        for (i in 0 until count) {
            val t = now - rt[i]
            val k = (1f - t / Fx.RIPPLE_S).pow(2) * alpha
            val front = Fx.RIPPLE_SPEED * side * t
            val s = Fx.RIPPLE_SIGMA * side * 1.4f
            val r0 = max(0f, front - s)
            val outer = front + s
            for (j in STOPS.indices) ringStops[j] = (r0 + STOPS[j] * (outer - r0)) / outer
            ringColors[0] = 0
            ringColors[1] = ((Fx.RIPPLE_SHADOW * k * 255).roundToInt().coerceIn(0, 255)) shl 24
            ringColors[2] = 0
            ringColors[3] = ((Fx.RIPPLE_LIGHT * k * 255).roundToInt().coerceIn(0, 255) shl 24) or 0xFFFFFF
            ringColors[4] = 0x00FFFFFF
            ringPaint.shader = RadialGradient(sx[i], sy[i], outer, ringColors, ringStops, Shader.TileMode.CLAMP)
            c.drawCircle(sx[i], sy[i], outer, ringPaint)
        }
        c.restore()
    }

    companion object {
        const val MAX_RIPPLES = 4
        private val STOPS = floatArrayOf(0f, 0.32f, 0.5f, 0.68f, 1f)
    }
}
