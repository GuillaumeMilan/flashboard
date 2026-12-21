package fr.pwall

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Contour lisse d'un masque : plus grand bloc, bord tracé sur les coins de pixels, lissage gaussien. */
object Outline {
    private val DX = intArrayOf(1, 0, -1, 0)
    private val DY = intArrayOf(0, 1, 0, -1)

    /** Le plus grand bloc 4-connexe : ses étiquettes, son numéro et son premier pixel dans l'ordre de balayage. */
    private class Blob(val label: IntArray, val id: Int, val start: Int, val count: Int)

    /** Points x0,y0,x1,y1… en coordonnées de grille (0..w, 0..h), ou null si le masque est vide. */
    fun trace(inside: BooleanArray, w: Int, h: Int, smoothing: Float = 0.02f): FloatArray? {
        val blob = largestBlob(inside, w, h) ?: return null
        return border(blob, w, h, smoothing)
    }

    /** Nombre de blocs 4-connexes du masque. */
    fun pieces(inside: BooleanArray, w: Int, h: Int) = largestBlob(inside, w, h)?.count ?: 0

    /** Vrai si (x, y) est dans le polygone x0,y0,x1,y1… (rayon vers la droite). */
    /** Aire du polygone x0,y0,x1,y1… */
    fun area(poly: FloatArray): Float {
        val n = poly.size / 2
        var sum = 0f
        for (i in 0 until n) {
            val j = (i + 1) % n
            sum += poly[2 * i] * poly[2 * j + 1] - poly[2 * j] * poly[2 * i + 1]
        }
        return abs(sum) / 2
    }

    /** Fermeture : comble les interstices de moins de 2r cases entre deux taches, sans les grossir. */
    fun close(inside: BooleanArray, w: Int, h: Int, r: Int) = spread(spread(inside, w, h, r, true), w, h, r, false)

    /** Étend sur un carré de rayon r les cases qui valent `value` (dilatation si true, érosion si false). */
    private fun spread(src: BooleanArray, w: Int, h: Int, r: Int, value: Boolean): BooleanArray {
        val rows = BooleanArray(w * h) { !value }
        for (y in 0 until h) for (x in 0 until w) {
            if (src[y * w + x] != value) continue
            for (k in max(0, x - r)..min(w - 1, x + r)) rows[y * w + k] = value
        }
        val out = BooleanArray(w * h) { !value }
        for (y in 0 until h) for (x in 0 until w) {
            if (rows[y * w + x] != value) continue
            for (k in max(0, y - r)..min(h - 1, y + r)) out[k * w + x] = value
        }
        return out
    }

    fun contains(poly: FloatArray, x: Float, y: Float): Boolean {
        val n = poly.size / 2
        var in_ = false
        var j = n - 1
        for (i in 0 until n) {
            val xi = poly[2 * i]
            val yi = poly[2 * i + 1]
            val xj = poly[2 * j]
            val yj = poly[2 * j + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) in_ = !in_
            j = i
        }
        return in_
    }

    private fun largestBlob(inside: BooleanArray, w: Int, h: Int): Blob? {
        val label = IntArray(w * h)
        val stack = IntArray(w * h)
        var best: Blob? = null
        var bestSize = 0
        var ids = 0
        for (s in 0 until w * h) {
            if (!inside[s] || label[s] != 0) continue
            val id = ++ids
            var top = 0
            stack[top++] = s
            label[s] = id
            var size = 0
            while (top > 0) {
                val p = stack[--top]
                size++
                val x = p % w
                val y = p / w
                if (x > 0 && inside[p - 1] && label[p - 1] == 0) { label[p - 1] = id; stack[top++] = p - 1 }
                if (x < w - 1 && inside[p + 1] && label[p + 1] == 0) { label[p + 1] = id; stack[top++] = p + 1 }
                if (y > 0 && inside[p - w] && label[p - w] == 0) { label[p - w] = id; stack[top++] = p - w }
                if (y < h - 1 && inside[p + w] && label[p + w] == 0) { label[p + w] = id; stack[top++] = p + w }
            }
            if (size > bestSize) {
                bestSize = size
                best = Blob(label, id, s, 0)
            }
        }
        return best?.let { Blob(it.label, it.id, it.start, ids) }
    }

    /** Longe le bord extérieur du bloc, l'intérieur à droite, puis lisse et sous-échantillonne. */
    private fun border(b: Blob, w: Int, h: Int, smoothing: Float): FloatArray {
        fun inBlob(x: Int, y: Int) = x in 0 until w && y in 0 until h && b.label[y * w + x] == b.id
        val sx = b.start % w
        val sy = b.start / w
        var xs = IntArray(256)
        var ys = IntArray(256)
        var m = 0
        var vx = sx
        var vy = sy
        var d = 0
        var guard = 4 * w * h + 8
        do {
            if (m == xs.size) {
                xs = xs.copyOf(m * 2)
                ys = ys.copyOf(m * 2)
            }
            xs[m] = vx
            ys[m] = vy
            m++
            val right: Boolean
            val left: Boolean
            when (d) {
                0 -> { right = inBlob(vx, vy); left = inBlob(vx, vy - 1) }
                1 -> { right = inBlob(vx - 1, vy); left = inBlob(vx, vy) }
                2 -> { right = inBlob(vx - 1, vy - 1); left = inBlob(vx - 1, vy) }
                else -> { right = inBlob(vx, vy - 1); left = inBlob(vx - 1, vy - 1) }
            }
            if (!right) d = (d + 1) % 4 else if (left) d = (d + 3) % 4
            vx += DX[d]
            vy += DY[d]
        } while ((vx != sx || vy != sy) && --guard > 0)

        if (m < 8) return FloatArray(2 * m) { (if (it % 2 == 0) xs[it / 2] else ys[it / 2]).toFloat() }
        val sigma = max(1.5f, smoothing * m)
        val radius = ceil(3 * sigma).toInt()
        val weights = FloatArray(2 * radius + 1) { val k = (it - radius) / sigma; exp(-0.5f * k * k) }
        val total = weights.sum()
        for (i in weights.indices) weights[i] /= total
        val step = max(1, (sigma / 2).roundToInt())
        val n = (m + step - 1) / step
        val out = FloatArray(2 * n)
        for (k in 0 until n) {
            var px = 0f
            var py = 0f
            for (j in -radius..radius) {
                val i = Math.floorMod(k * step + j, m)
                px += weights[j + radius] * xs[i]
                py += weights[j + radius] * ys[i]
            }
            out[2 * k] = px
            out[2 * k + 1] = py
        }
        return out
    }
}
