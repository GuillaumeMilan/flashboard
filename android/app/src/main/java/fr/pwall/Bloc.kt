package fr.pwall

import android.graphics.Path
import android.graphics.RectF
import kotlin.math.max
import kotlin.math.min

/** Le rôle d'une prise dans le bloc, comme sur une planche Kilter. */
enum class Role(val label: String, val color: Int) {
    START("Départ", 0xFF00E676.toInt()), HAND("Prise", 0xFF2979FF.toInt()),
    FOOT("Pied", 0xFFFFD600.toInt()), FINISH("Fin", 0xFFFF1744.toInt())
}

/** Un rectangle de la photo : la photo entière ou une fenêtre zoomée. */
class Area(val x0: Int, val y0: Int, val w: Int, val h: Int)

/** Une zone de la photo déjà encodée. Seul le cache la garde : une prise ne retient que sa `Area`, pas les embeddings. */
class Region(val area: Area, val emb: Embedding)

/** Le contour d'une prise : points en coordonnées photo (pour le toucher) et tracé lissé (pour l'affichage). */
class Contour(val points: FloatArray, val path: Path) {
    val area = Outline.area(points)
    val box = RectF().also { path.computeBounds(it, true) }

    /** Recouvrement des boîtes englobantes (intersection sur union) : proche de 1 pour deux fois la même prise. */
    fun overlap(o: Contour): Float {
        val w = min(box.right, o.box.right) - max(box.left, o.box.left)
        val h = min(box.bottom, o.box.bottom) - max(box.top, o.box.top)
        if (w <= 0f || h <= 0f) return 0f
        return w * h / (box.width() * box.height() + o.box.width() * o.box.height() - w * h)
    }
}

/**
 * Une prise du bloc : son rôle, son contour, et ce qui l'a produit (zone, trois masques, masque affiché).
 * Une prise fusionnée à la main n'a plus de masques.
 * `origin` est le contour de la première détection : il ne change ni par « Autre contour » ni par fusion.
 */
class Hold(var area: Area?, var masks: Masks?, var index: Int, var role: Role, var contour: Contour, val origin: Contour)

/** Tracé fermé qui passe par les points x0,y0,x1,y1… (spline de Catmull-Rom). */
fun splinePath(p: FloatArray): Path {
    val n = p.size / 2
    val path = Path()
    if (n == 0) return path
    fun x(i: Int) = p[2 * Math.floorMod(i, n)]
    fun y(i: Int) = p[2 * Math.floorMod(i, n) + 1]
    path.moveTo(x(0), y(0))
    for (i in 0 until n) {
        path.cubicTo(
            x(i) + (x(i + 1) - x(i - 1)) / 6, y(i) + (y(i + 1) - y(i - 1)) / 6,
            x(i + 1) - (x(i + 2) - x(i)) / 6, y(i + 1) - (y(i + 2) - y(i)) / 6,
            x(i + 1), y(i + 1),
        )
    }
    path.close()
    return path
}
