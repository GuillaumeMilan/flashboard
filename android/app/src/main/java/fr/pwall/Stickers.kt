package fr.pwall

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Les couleurs de salle, telles qu'on les voit sur un autocollant ou dans la feuille de cotation. */
val GRADE_RGB = mapOf(
    "jaune" to 0xFFFFD21F.toInt(), "vert" to 0xFF2EAD4B.toInt(), "bleu" to 0xFF2F6FE4.toInt(),
    "rouge" to 0xFFE5332A.toInt(), "noir" to 0xFF1B1D21.toInt(), "violet" to 0xFF7E3FBF.toInt(),
)

/** Ce qu'un autocollant écrit, tiré de `BlocMeta` ; null quand l'information manque : il n'est alors pas dessiné. */
class StickerContent(val kind: StickerKind, val text: String, val swatch: Int? = null, val rule: Rule? = null)

fun stickerContent(kind: StickerKind, meta: BlocMeta): StickerContent? = when (kind) {
    StickerKind.Name -> meta.name.takeIf { it.isNotEmpty() }?.let { StickerContent(kind, it) }
    StickerKind.Grade -> meta.grade?.let { StickerContent(kind, it.display, it.color?.let { c -> GRADE_RGB[c] }) }
    StickerKind.Note -> meta.note.takeIf { it.isNotEmpty() }?.let { StickerContent(kind, it) }
    is StickerKind.OfRule -> if (kind.rule in meta.rules) StickerContent(kind, kind.rule.label, rule = kind.rule) else null
}

/** L'icône d'une règle (ou l'astérisque du texte libre) : un dessin de grille 24, teinté, avec sa barre d'interdiction. */
class RuleIcon(ctx: Context, rule: Rule?) : Drawable() {
    private val base = ContextCompat.getDrawable(ctx, iconOf(rule))!!.mutate()
    private val bar = if (rule in BARRED) ContextCompat.getDrawable(ctx, R.drawable.ic_rule_bar)!!.mutate() else null
    private val knock = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    var ink = Palette.TEXT
    /** Le fond sur lequel l'icône est posée : la barre y découpe une réserve. */
    var background = Color.WHITE
    /** Pixels écran par unité des limites : un dessin vectoriel se rastérise à la taille de ses limites, il faut la lui donner pour qu'il reste net. */
    var detail = 1f

    override fun draw(c: Canvas) {
        val b = bounds
        val d = detail.coerceIn(1f, 24f)
        c.save()
        c.translate(b.left.toFloat(), b.top.toFloat())
        c.scale(1f / d, 1f / d)
        val s = (min(b.width(), b.height()) * d).roundToInt()
        base.setBounds(0, 0, s, s)
        base.setTint(ink)
        base.draw(c)
        if (bar != null) {
            val u = s / 24f
            knock.color = background
            knock.strokeWidth = 4f * u
            c.drawLine(4.5f * u, 20.5f * u, 20.5f * u, 3.5f * u, knock)
            bar.setBounds(0, 0, s, s)
            bar.setTint(ink)
            bar.draw(c)
        }
        c.restore()
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        val BARRED = setOf(Rule.NO_FOOT, Rule.NO_MATCH, Rule.NO_ARETE)

        fun iconOf(rule: Rule?) = when (rule) {
            Rule.FEET_OPEN -> R.drawable.ic_rule_feet_open
            Rule.NO_FOOT -> R.drawable.ic_rule_no_foot
            Rule.NO_MATCH -> R.drawable.ic_rule_no_match
            Rule.SIT_START -> R.drawable.ic_rule_sit_start
            Rule.LOOP -> R.drawable.ic_rule_loop
            Rule.UP_DOWN -> R.drawable.ic_rule_up_down
            Rule.NO_ARETE -> R.drawable.ic_rule_no_arete
            null -> R.drawable.ic_rule_note
        }
    }
}

/**
 * Dessine un autocollant. Toutes les mesures de ce fichier sont en « dp d'autocollant » : à l'écran comme à l'export,
 * 1 dp vaut `unit` pixels de photo, c'est-à-dire `min(largeur, hauteur) / 380` ; l'autocollant a donc la même taille
 * relative à la photo partout (le 380 est la largeur du téléphone de la maquette).
 */
class StickerPainter(private val ctx: Context) {
    private val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gradient = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, 0f, 1f, 0f, Palette.GRAD, Palette.STOPS, Shader.TileMode.CLAMP)
    }
    private val shaderMatrix = Matrix()
    private val box = RectF()
    private val icons = HashMap<Rule?, RuleIcon>()
    private val bold = Typeface.create("sans-serif-medium", Typeface.BOLD)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    class Size(val w: Float, val h: Float)

    private fun measure(s: String, sp: Float, face: Typeface): Float {
        text.typeface = face
        text.textSize = sp
        return text.measureText(s)
    }

    private fun plain(c: StickerContent) = c.kind == StickerKind.Grade && c.swatch == null

    /** Taille à l'échelle 1, en dp d'autocollant. */
    fun size(c: StickerContent, compact: Boolean): Size = when {
        c.kind == StickerKind.Name -> Size(measure(c.text, 18f, bold) + 36f, 44f)
        plain(c) -> Size(max(60f, measure(c.text, 20f, bold) + 36f), 44f)
        c.kind == StickerKind.Grade -> Size(measure(c.text, 17f, bold) + 60f, 44f)
        compact && c.kind is StickerKind.OfRule -> Size(36f, 36f)
        else -> Size(measure(c.text, 14f, medium) + 52f, 36f)
    }

    /**
     * Dessine l'autocollant de centre (`cx`, `cy`) en pixels photo, sur un canevas déjà en coordonnées photo.
     * `view` : pixels écran par pixel photo (1 à l'export), pour garder les icônes nettes ; `lift` : 1,06 quand on le tient ;
     * `alpha` : sa transparence.
     */
    fun draw(c: Canvas, content: StickerContent, s: Sticker, cx: Float, cy: Float, unit: Float, view: Float, lift: Float = 1f, alpha: Float = 1f) {
        val size = size(content, s.compact)
        val k = unit * s.scale * lift
        val w = size.w
        val h = size.h
        val saved = c.save()
        c.translate(cx, cy)
        c.rotate(s.rotation)
        c.scale(k, k)
        if (alpha < 1f) c.saveLayerAlpha(-w / 2 - 14f, -h / 2 - 14f, w / 2 + 14f, h / 2 + 22f, (alpha * 255).roundToInt())
        shadow(c, w, h, lift > 1f)
        val inverted = content.kind == StickerKind.Name
        box.set(-w / 2, -h / 2, w / 2, h / 2)
        val r = h / 2
        // Filet sombre d'un dp autour du liseré, pour se détacher d'une photo claire comme d'une photo sombre.
        fill.color = HAIRLINE
        c.drawRoundRect(box.left - 1f, box.top - 1f, box.right + 1f, box.bottom + 1f, r + 1f, r + 1f, fill)
        shaderMatrix.setScale(w, 1f)
        shaderMatrix.postTranslate(-w / 2, 0f)
        gradient.shader.setLocalMatrix(shaderMatrix)
        // Le nom est inversé : corps en dégradé, liseré blanc.
        fill.color = Color.WHITE
        c.drawRoundRect(box, r, r, if (inverted) fill else gradient)
        box.inset(2f, 2f)
        c.drawRoundRect(box, r - 2f, r - 2f, if (inverted) gradient else fill)
        box.inset(-2f, -2f)
        content(c, content, s.compact, w, h, view * k)
        c.restoreToCount(saved)   // le calque de transparence ouvert plus haut compte pour une sauvegarde de plus
    }

    /** Ombre portée : un trait serré et une lueur large, décalée vers le bas, faites de couches translucides. */
    private fun shadow(c: Canvas, w: Float, h: Float, lifted: Boolean) {
        val dy = if (lifted) 9f else 4f
        val layers = 6
        fill.color = (0x0B shl 24)
        for (i in layers downTo 1) {
            val e = (if (lifted) 12f else 8f) * i / layers
            c.drawRoundRect(-w / 2 - e, -h / 2 - e + dy, w / 2 + e, h / 2 + e + dy, h / 2 + e, h / 2 + e, fill)
        }
        fill.color = 0x4D000000
        c.drawRoundRect(-w / 2 - 1f, -h / 2, w / 2 + 1f, h / 2 + 2f, h / 2 + 1f, h / 2 + 1f, fill)
    }

    private fun content(c: Canvas, content: StickerContent, compact: Boolean, w: Float, h: Float, pixels: Float) {
        text.color = Palette.TEXT
        when {
            content.kind == StickerKind.Name -> {
                text.color = Palette.ON_GRAD
                centred(c, content.text, 18f, bold, 0f)
            }
            plain(content) -> centred(c, content.text, 20f, bold, 0f)
            content.kind == StickerKind.Grade -> {
                val x = -w / 2 + 10f
                fill.color = content.swatch!!
                c.drawCircle(x + 12f, 0f, 12f, fill)
                fill.style = Paint.Style.STROKE
                fill.strokeWidth = 1.5f
                fill.color = 0x330B0C10
                c.drawCircle(x + 12f, 0f, 11.25f, fill)
                fill.style = Paint.Style.FILL
                text.color = Palette.TEXT
                leftAligned(c, content.text, 17f, bold, x + 32f)
            }
            else -> {
                val icon = icons.getOrPut(content.rule) { RuleIcon(ctx, content.rule) }
                icon.ink = Palette.TEXT
                icon.background = Color.WHITE
                icon.detail = pixels
                val ix = if (compact) -10f else -w / 2 + 10f
                icon.setBounds(0, 0, 20, 20)
                c.save()
                c.translate(ix, -10f)
                icon.draw(c)
                c.restore()
                if (!compact) leftAligned(c, content.text, 14f, medium, ix + 26f)
            }
        }
    }

    private fun centred(c: Canvas, s: String, sp: Float, face: Typeface, x: Float) {
        text.typeface = face
        text.textSize = sp
        text.textAlign = Paint.Align.CENTER
        c.drawText(s, x, baseline(), text)
    }

    private fun leftAligned(c: Canvas, s: String, sp: Float, face: Typeface, x: Float) {
        text.typeface = face
        text.textSize = sp
        text.textAlign = Paint.Align.LEFT
        c.drawText(s, x, baseline(), text)
    }

    private fun baseline() = -(text.fontMetrics.ascent + text.fontMetrics.descent) / 2f

    /**
     * Le point (`px`, `py`), en pixels photo, touche-t-il l'autocollant ? La zone touchable fait au moins 44 dp à l'écran
     * (`view` : pixels écran par pixel photo), et un autocollant qui couvre plus de 40 % de la vue ne s'attrape plus :
     * le doigt déplace alors la photo.
     */
    fun hit(content: StickerContent, s: Sticker, photoW: Int, photoH: Int, view: Float, density: Float, viewArea: Float, px: Float, py: Float): Boolean {
        val unit = stickerUnit(photoW, photoH)
        val k = unit * s.scale
        val size = size(content, s.compact)
        if (size.w * size.h * (k * view) * (k * view) > HUGE * viewArea) return false
        val a = Math.toRadians(-s.rotation.toDouble())
        val dx = px - s.x * photoW
        val dy = py - s.y * photoH
        val lx = (dx * cos(a) - dy * sin(a)).toFloat() / k
        val ly = (dx * sin(a) + dy * cos(a)).toFloat() / k
        val touch = 22f * density / (k * view)
        return abs(lx) <= max(size.w / 2, touch) && abs(ly) <= max(size.h / 2, touch)
    }

    companion object {
        private const val HAIRLINE = 0xB30B0C10.toInt()
        private const val HUGE = 0.4f
        private const val UNIT_DIV = 380f

        /** Pixels de photo par dp d'autocollant. */
        fun stickerUnit(photoW: Int, photoH: Int) = min(photoW, photoH) / UNIT_DIV

        /**
         * Où poser un autocollant neuf : le nom en haut à gauche, la cotation dessous, les règles et le texte libre empilés
         * depuis le bas à droite, sur le premier emplacement qu'aucun autocollant n'occupe.
         */
        const val EMPTY_WIDTH = 100f   // largeur supposée d'un autocollant posé avant d'avoir son texte

        fun defaultPlace(painter: StickerPainter, kind: StickerKind, meta: BlocMeta, placed: List<Sticker>, photoW: Int, photoH: Int): Sticker {
            val u = stickerUnit(photoW, photoH)
            val mine = stickerContent(kind, meta)?.let { painter.size(it, kind is StickerKind.OfRule) } ?: Size(EMPTY_WIDTH, 36f)
            val icon = kind is StickerKind.OfRule   // une règle se pose en icône seule
            fun at(xDp: Float, yDp: Float) = Sticker(kind, (xDp * u / photoW).coerceIn(0f, 1f), (yDp * u / photoH).coerceIn(0f, 1f), compact = icon)
            val pw = photoW / u
            val ph = photoH / u
            return when (kind) {
                StickerKind.Name -> at(12f + mine.w / 2, 12f + mine.h / 2)
                StickerKind.Grade -> at(12f + mine.w / 2, (if (placed.any { it.kind == StickerKind.Name }) 64f else 12f) + mine.h / 2)
                else -> {
                    val others = placed.mapNotNull { o -> stickerContent(o.kind, meta)?.let { o to painter.size(it, o.compact) } }
                    fun candidate(slot: Int) = at(pw - 8f - mine.w / 2, ph - 8f - slot * 42f - mine.h / 2)
                    fun free(cand: Sticker) = others.none { (o, sz) ->
                        abs(o.x - cand.x) * photoW / u < (sz.w * o.scale + mine.w) / 2 && abs(o.y - cand.y) * photoH / u < (sz.h * o.scale + mine.h) / 2
                    }
                    candidate((0 until Sticker.MAX_COUNT).firstOrNull { free(candidate(it)) } ?: 0)
                }
            }
        }
    }
}
