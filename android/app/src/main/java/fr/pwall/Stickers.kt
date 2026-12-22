package fr.pwall

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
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

/** L'icône d'une règle (ou du texte libre), teintée. */
class RuleIcon(ctx: Context, rule: Rule?) : Drawable() {
    private val base = ContextCompat.getDrawable(ctx, iconOf(rule))!!.mutate()
    var ink = Palette.TEXT
    /** Pixels écran par unité des limites : un dessin vectoriel se rastérise à la taille de ses limites, il faut la lui donner pour qu'il reste net. */
    var detail = 1f

    override fun draw(c: Canvas) {
        val b = bounds
        val d = detail.coerceIn(1f, 24f)
        val saved = c.save()
        c.translate(b.left.toFloat(), b.top.toFloat())
        c.scale(1f / d, 1f / d)
        val s = (min(b.width(), b.height()) * d).roundToInt()
        base.setBounds(0, 0, s, s)
        base.setTint(ink)
        base.draw(c)
        c.restoreToCount(saved)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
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
 *
 * `style`, commun à tous les autocollants du bloc : 0, le nom sur le dégradé et les autres sur blanc ; 1, tous sur blanc,
 * le nom en texte dégradé ; 2, tous sur encre translucide.
 */
class StickerPainter(private val ctx: Context) {
    private val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gradient = unitGradient(Palette.GRAD)
    private val deep = unitGradient(StickerSpec.NAME_DEEP)
    private val bright = unitGradient(StickerSpec.NAME_BRIGHT)
    private val shaderMatrix = Matrix()
    private val box = RectF()
    private val icons = HashMap<Rule?, RuleIcon>()

    private fun unitGradient(colors: IntArray) = LinearGradient(0f, 0f, 1f, 0f, colors, Palette.STOPS, Shader.TileMode.CLAMP)

    /** Étale le dégradé sur la largeur `w`, centrée. */
    private fun spread(shader: LinearGradient, w: Float) = shader.apply {
        shaderMatrix.setScale(w, 1f)
        shaderMatrix.postTranslate(-w / 2, 0f)
        setLocalMatrix(shaderMatrix)
    }

    private fun face(c: StickerContent) {
        val (sp, typeface) = when (c.kind) {
            StickerKind.Name -> Type.TITLE to Type.BOLD
            StickerKind.Grade -> Type.BODY to Type.BOLD
            else -> Type.LABEL to Type.MEDIUM
        }
        text.textSize = sp
        text.typeface = typeface
        text.letterSpacing = if (c.kind == StickerKind.Name) -0.01f else 0f
    }

    private fun measure(c: StickerContent): Float {
        face(c)
        return text.measureText(c.text)
    }

    /** Taille à l'échelle 1, en dp d'autocollant. */
    fun size(c: StickerContent): Size = when (c.kind) {
        StickerKind.Name -> Size(measure(c) + 2 * StickerSpec.PAD_NAME, StickerSpec.H)
        StickerKind.Grade -> Size(
            if (c.swatch != null) measure(c) + 2 * StickerSpec.PAD + StickerSpec.SWATCH + StickerSpec.GAP
            else max(StickerSpec.MIN_GRADE_W, measure(c) + 2 * StickerSpec.PAD),
            StickerSpec.H,
        )
        StickerKind.Note -> Size(measure(c) + 2 * StickerSpec.PAD, StickerSpec.H_NOTE)
        is StickerKind.OfRule -> Size(StickerSpec.H, StickerSpec.H)
    }

    /** La mise en page des autocollants d'une photo, à la taille qu'ils y ont avec ce que dit `meta`. */
    fun layout(meta: BlocMeta, photoW: Int, photoH: Int): StickerLayout {
        val u = stickerUnit(photoW, photoH)
        return StickerLayout(photoW / u, photoH / u) { kind -> stickerContent(kind, meta)?.let { size(it) } }
    }

    /**
     * Dessine l'autocollant de centre (`cx`, `cy`) en pixels photo, sur un canevas déjà en coordonnées photo.
     * `view` : pixels écran par pixel photo (1 à l'export), pour garder les icônes nettes ; `lift` : plus de 1 quand on le tient ;
     * `alpha` : sa transparence.
     */
    fun draw(c: Canvas, content: StickerContent, s: Sticker, cx: Float, cy: Float, unit: Float, view: Float, style: Int, lift: Float = 1f, alpha: Float = 1f) {
        val size = size(content)
        val k = unit * s.scale * lift
        val w = size.w
        val h = size.h
        val saved = c.save()
        c.translate(cx, cy)
        c.rotate(s.rotation)
        c.scale(k, k)
        if (alpha < 1f) c.saveLayerAlpha(-w / 2 - BLEED, -h / 2 - BLEED, w / 2 + BLEED, h / 2 + BLEED, (alpha * 255).roundToInt())
        box.set(-w / 2, -h / 2, w / 2, h / 2)
        surface(c, content, style, if (content.kind is StickerKind.OfRule) h / 2 else StickerSpec.RADIUS, lift > 1f)
        content(c, content, style, w, view * k)
        c.restoreToCount(saved)   // le calque de transparence compte pour une sauvegarde de plus
    }

    /** Le fond et son unique bord : une ombre, plus haute quand on tient l'autocollant ; le fond sombre se passe d'ombre. */
    private fun surface(c: Canvas, content: StickerContent, style: Int, r: Float, lifted: Boolean) {
        if (style == SMOKED) {
            fill.color = SMOKE
            c.drawRoundRect(box, r, r, fill)
            return
        }
        val graded = style == 0 && content.kind == StickerKind.Name
        val dy = if (lifted) 8f else 1f
        val color = if (lifted) SHADOW_HELD else SHADOW
        // Avant Android 9, le canevas matériel ne dessine pas l'ombre d'une forme : un seul aplat décalé en tient lieu.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P && c.isHardwareAccelerated) {
            fill.color = color
            c.drawRoundRect(box.left, box.top + dy, box.right, box.bottom + dy, r, r, fill)
        } else {
            fill.setShadowLayer(if (lifted) 12f else 3f, 0f, dy, color)
        }
        fill.color = if (graded) Palette.G2 else Palette.SURFACE
        c.drawRoundRect(box, r, r, fill)
        fill.clearShadowLayer()
        if (graded) {
            fill.shader = spread(gradient, box.width())
            c.drawRoundRect(box, r, r, fill)
            fill.shader = null
        }
    }

    private fun content(c: Canvas, content: StickerContent, style: Int, w: Float, pixels: Float) {
        val ink = if (style == SMOKED) Palette.SURFACE else Palette.TEXT
        if (content.kind is StickerKind.OfRule) {
            val icon = icons.getOrPut(content.rule) { RuleIcon(ctx, content.rule) }
            icon.ink = ink
            icon.detail = pixels
            val half = (StickerSpec.ICON / 2).toInt()
            icon.setBounds(-half, -half, half, half)
            icon.draw(c)
            return
        }
        face(content)
        text.color = ink
        var x = 0f
        val swatch = content.swatch
        if (swatch != null) {
            val r = StickerSpec.SWATCH / 2
            val centre = -w / 2 + StickerSpec.PAD + r
            fill.color = swatch
            c.drawCircle(centre, 0f, r, fill)
            fill.style = Paint.Style.STROKE
            fill.strokeWidth = 1f
            fill.color = if (style == SMOKED) Palette.SWATCH_EDGE_DARK else Palette.SWATCH_EDGE
            c.drawCircle(centre, 0f, r - 0.5f, fill)
            fill.style = Paint.Style.FILL
            x = (StickerSpec.SWATCH + StickerSpec.GAP) / 2
        }
        if (content.kind == StickerKind.Name && style != 0) {
            text.color = Palette.TEXT   // opaque : la couleur vient du dégradé
            text.shader = spread(if (style == SMOKED) bright else deep, text.measureText(content.text))
        }
        text.textAlign = Paint.Align.CENTER
        c.drawText(content.text, x, -(text.fontMetrics.ascent + text.fontMetrics.descent) / 2f, text)
        text.shader = null
    }

    /**
     * Le point (`px`, `py`), en pixels photo, touche-t-il l'autocollant ? La zone touchable fait au moins 44 dp à l'écran
     * (`view` : pixels écran par pixel photo), et un autocollant qui couvre plus de 40 % de la vue ne s'attrape plus :
     * le doigt déplace alors la photo.
     */
    fun hit(content: StickerContent, s: Sticker, photoW: Int, photoH: Int, view: Float, density: Float, viewArea: Float, px: Float, py: Float): Boolean {
        val unit = stickerUnit(photoW, photoH)
        val k = unit * s.scale
        val size = size(content)
        if (size.w * size.h * (k * view) * (k * view) > HUGE * viewArea) return false
        val a = Math.toRadians(-s.rotation.toDouble())
        val dx = px - s.x * photoW
        val dy = py - s.y * photoH
        val lx = (dx * cos(a) - dy * sin(a)).toFloat() / k
        val ly = (dx * sin(a) + dy * cos(a)).toFloat() / k
        val touch = Dim.CONTROL / 2f * density / (k * view)
        return abs(lx) <= max(size.w / 2, touch) && abs(ly) <= max(size.h / 2, touch)
    }

    companion object {
        private const val SMOKED = 2   // style sur encre translucide
        private val SMOKE = ((StickerSpec.SMOKE * 255).roundToInt() shl 24) or (Palette.TEXT and 0xFFFFFF)
        private const val SHADOW = 0x4D000000
        private const val SHADOW_HELD = 0x2914171A
        private const val BLEED = 32f   // ce que l'ombre dépasse de l'autocollant, pour le calque de transparence
        private const val HUGE = 0.4f
        private const val UNIT_DIV = 380f
        private const val STEP = StickerSpec.H + StickerSpec.GAP

        /** Pixels de photo par dp d'autocollant. */
        fun stickerUnit(photoW: Int, photoH: Int) = min(photoW, photoH) / UNIT_DIV

        const val EMPTY_WIDTH = 100f   // largeur supposée d'un autocollant posé avant d'avoir son texte

        /**
         * Où poser un autocollant neuf : le nom en haut à gauche, la cotation dessous ; les règles en rangée depuis le
         * bas à droite, le texte libre au-dessus d'elles ; chaque fois sur le premier emplacement libre.
         */
        fun defaultPlace(painter: StickerPainter, kind: StickerKind, meta: BlocMeta, placed: List<Sticker>, photoW: Int, photoH: Int): Sticker {
            val u = stickerUnit(photoW, photoH)
            val rule = kind is StickerKind.OfRule   // une règle se pose en icône seule
            val mine = stickerContent(kind, meta)?.let { painter.size(it) }
                ?: Size(EMPTY_WIDTH, if (kind == StickerKind.Note) StickerSpec.H_NOTE else StickerSpec.H)
            fun at(xDp: Float, yDp: Float) = Sticker(kind, (xDp * u / photoW).coerceIn(0f, 1f), (yDp * u / photoH).coerceIn(0f, 1f), compact = rule)
            val pw = photoW / u
            val ph = photoH / u
            val m = StickerSpec.MARGIN
            return when (kind) {
                StickerKind.Name -> at(m + mine.w / 2, m + mine.h / 2)
                StickerKind.Grade -> at(m + mine.w / 2, m + (if (placed.any { it.kind == StickerKind.Name }) STEP else 0f) + mine.h / 2)
                else -> {
                    val others = placed.mapNotNull { o -> stickerContent(o.kind, meta)?.let { o to painter.size(it) } }
                    val columns = if (rule) max(1, ((pw - 2 * m + StickerSpec.GAP) / STEP).toInt()) else 1
                    fun candidate(slot: Int) = at(pw - m - mine.w / 2 - slot % columns * STEP, ph - m - slot / columns * STEP - mine.h / 2)
                    fun free(cand: Sticker) = others.none { (o, sz) ->
                        abs(o.x - cand.x) * photoW / u < (sz.w * o.scale + mine.w) / 2 && abs(o.y - cand.y) * photoH / u < (sz.h * o.scale + mine.h) / 2
                    }
                    candidate((0 until Sticker.MAX_COUNT * columns).firstOrNull { free(candidate(it)) } ?: 0)
                }
            }
        }

        /** Avant la première règle : le texte libre resté à sa place en bas à droite monte pour laisser la rangée. */
        fun liftNote(painter: StickerPainter, meta: BlocMeta, placed: List<Sticker>, photoW: Int, photoH: Int): List<Sticker> {
            if (placed.any { it.kind is StickerKind.OfRule }) return placed
            val u = stickerUnit(photoW, photoH)
            return placed.map { s ->
                val content = if (s.kind == StickerKind.Note) stickerContent(s.kind, meta) else null
                if (content == null || s.scale != 1f || s.rotation != 0f) return@map s
                val size = painter.size(content)
                val right = photoW / u - s.x * photoW / u - size.w / 2
                val bottom = photoH / u - s.y * photoH / u - size.h / 2
                if (abs(right - StickerSpec.MARGIN) > 1f || abs(bottom - StickerSpec.MARGIN) > 1f) s
                else s.copy(y = s.y - STEP * u / photoH)
            }
        }
    }
}
