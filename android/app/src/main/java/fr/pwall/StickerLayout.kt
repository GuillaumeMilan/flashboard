package fr.pwall

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Taille d'un autocollant à l'échelle 1, en dp d'autocollant. */
class Size(val w: Float, val h: Float)

/** Rectangle droit, en dp d'autocollant depuis l'angle haut gauche de la photo. `axis` : 0 horizontal, 1 vertical. */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun lo(axis: Int) = if (axis == 0) left else top
    fun hi(axis: Int) = if (axis == 0) right else bottom
    fun mid(axis: Int) = (lo(axis) + hi(axis)) / 2
    fun moved(dx: Float, dy: Float) = Box(left + dx, top + dy, right + dx, bottom + dy)
    fun union(o: Box) = Box(min(left, o.left), min(top, o.top), max(right, o.right), max(bottom, o.bottom))
    fun contains(x: Float, y: Float, pad: Float) = x >= left - pad && x <= right + pad && y >= top - pad && y <= bottom + pad
}

/** Un repère à dessiner, en dp d'autocollant. */
sealed class Guide {
    /** Une droite à la position `pos` de l'axe `axis`, de `from` à `to` sur l'autre axe. */
    data class Line(val axis: Int, val pos: Float, val from: Float, val to: Float) : Guide()
    /** Le pas entre deux voisins : de `from` à `to` le long de `axis`, à la position `at` de l'autre axe. */
    data class Step(val axis: Int, val from: Float, val to: Float, val at: Float) : Guide()
    /** Une rotation accrochée : un trait par le centre, incliné comme l'autocollant. */
    data class Turn(val x: Float, val y: Float, val angle: Float, val half: Float) : Guide()
}

/** Ce qui accroche ; l'ordre est la priorité à distance égale. */
enum class CatchType { MARGIN, AXIS, EDGE_LOW, EDGE_HIGH, CENTRE, STEP, TURN, CORNER }

/** Une accroche, pour ne vibrer qu'à la nouveauté. */
data class Catch(val type: CatchType, val axis: Int = 0, val other: StickerKind? = null, val at: Float = 0f)

class Snap(val dx: Float, val dy: Float, val guides: List<Guide>, val catches: Set<Catch>)

/** L'état de la photo pendant qu'on déplace un autocollant. `slot` : le centre de la place qui l'attend dans `corner`. */
class DragStep(
    val stickers: List<Sticker>, val held: Sticker, val corner: Corner?, val slot: Pair<Float, Float>?,
    val guides: List<Guide>, val catches: Set<Catch>,
)

/**
 * La mise en page des autocollants sur une photo de `width` × `height` dp d'autocollant : repères du placement libre et
 * piles des quatre coins. Les positions des `Sticker` restent en fraction de la photo. `size` rend null quand
 * l'autocollant n'a rien à dire : il n'occupe alors aucune place.
 */
class StickerLayout(val width: Float, val height: Float, private val size: (StickerKind) -> Size?) {
    private fun cx(s: Sticker) = s.x * width
    private fun cy(s: Sticker) = s.y * height
    private fun at(s: Sticker, x: Float, y: Float) = s.copy(x = x / width, y = y / height)

    /** Le rectangle droit qui contient l'autocollant, même tourné ou agrandi ; une règle reste un disque. */
    fun box(s: Sticker): Box? {
        val z = size(s.kind) ?: return null
        var hw = z.w / 2
        var hh = z.h / 2
        if (s.kind !is StickerKind.OfRule && s.rotation != 0f) {
            val a = Math.toRadians(s.rotation.toDouble())
            val c = abs(cos(a)).toFloat()
            val n = abs(sin(a)).toFloat()
            hw = (z.w * c + z.h * n) / 2
            hh = (z.w * n + z.h * c) / 2
        }
        return Box(cx(s) - hw * s.scale, cy(s) - hh * s.scale, cx(s) + hw * s.scale, cy(s) + hh * s.scale)
    }

    // ---- Les piles des coins ----

    /**
     * Les centres des places d'une pile : en partant du bord, une ligne par autocollant à texte puis la rangée de règles
     * (l'inverse dans un coin du bas, pour se lire toujours nom, cotation, texte, règles).
     */
    fun slots(corner: Corner, items: List<Sticker>): Map<StickerKind, Pair<Float, Float>> {
        val m = StickerSpec.MARGIN
        val gap = StickerSpec.GAP
        fun w(s: Sticker) = (size(s.kind)?.w ?: 0f) * s.scale
        fun h(s: Sticker) = (size(s.kind)?.h ?: 0f) * s.scale
        val texts = listOf(StickerKind.Name, StickerKind.Grade, StickerKind.Note)
            .mapNotNull { k -> items.firstOrNull { it.kind == k } }.map { listOf(it) }
        val rows = ArrayList<ArrayList<Sticker>>()
        var used = 0f
        for (s in items.filter { it.kind is StickerKind.OfRule }.sortedBy { it.dock?.rank ?: 0f }) {
            if (rows.isEmpty() || used + gap + w(s) > width - 2 * m + 0.01f) {
                rows.add(ArrayList())
                used = w(s)
            } else used += gap + w(s)
            rows.last().add(s)
        }
        val sx = if (corner.right) -1f else 1f
        val sy = if (corner.bottom) -1f else 1f
        var y = if (corner.bottom) height - m else m
        val out = LinkedHashMap<StickerKind, Pair<Float, Float>>()
        for (line in if (corner.bottom) rows + texts.asReversed() else texts + rows) {
            val tall = line.maxOf { h(it) }
            var x = if (corner.right) width - m else m
            for (s in line) {
                out[s.kind] = (x + sx * w(s) / 2) to (y + sy * tall / 2)
                x += sx * (w(s) + gap)
            }
            y += sy * (tall + gap)
        }
        return out
    }

    private fun docked(list: List<Sticker>, corner: Corner) = list.filter { it.dock?.corner == corner && size(it.kind) != null }

    /**
     * Remet chaque pile en place et numérote les rangées. L'autocollant `held` ne bouge pas : sa place est rendue à part.
     * L'ordre de la liste est conservé.
     */
    fun arrange(list: List<Sticker>, held: StickerKind? = null): Pair<List<Sticker>, Pair<Float, Float>?> {
        val out = list.associateByTo(LinkedHashMap()) { it.kind }
        var slot: Pair<Float, Float>? = null
        for (corner in Corner.values()) {
            val items = docked(list, corner)
            if (items.isEmpty()) continue
            val places = slots(corner, items)
            val ranks = items.filter { it.kind is StickerKind.OfRule }.sortedBy { it.dock?.rank ?: 0f }.map { it.kind }
            for (s in items) {
                val (x, y) = places.getValue(s.kind)
                var next = s.copy(dock = Dock(corner, max(0, ranks.indexOf(s.kind)).toFloat()))
                if (s.kind == held) slot = x to y
                else if (abs(cx(s) - x) > 0.01f || abs(cy(s) - y) > 0.01f) {
                    next = next.copy(x = (x / width).coerceIn(0f, 1f), y = (y / height).coerceIn(0f, 1f))
                }
                out[s.kind] = next
            }
        }
        return out.values.toList() to slot
    }

    /**
     * Le coin où l'autocollant tenu se rangerait : son angle est à moins de `ZONE` des deux bords, ou son centre est sur la
     * pile déjà rangée, ou encore sur la place `home` d'où on l'a pris (sans quoi agrandir le bout d'une rangée le
     * sortirait). Seul un autocollant droit se range.
     */
    private fun zone(others: List<Sticker>, held: Sticker, home: Dock?, resized: Boolean): Corner? {
        if (held.rotation != 0f) return null
        val b = box(held) ?: return null
        var best: Corner? = null
        var bestDistance = Float.MAX_VALUE
        for (corner in Corner.values()) {
            val dx = if (corner.right) width - b.right else b.left
            val dy = if (corner.bottom) height - b.bottom else b.top
            var inside = dx <= ZONE && dy <= ZONE
            if (!inside) {
                val items = docked(others, corner)
                val places = slots(corner, items)
                val pile = items.mapNotNull { s -> places[s.kind]?.let { box(at(s, it.first, it.second)) } }.reduceOrNull(Box::union)
                inside = pile?.contains(cx(held), cy(held), PILE_PAD) == true
            }
            if (!inside) inside = atHome(others, held, home, corner, resized)
            val distance = hypot(dx, dy)
            if (inside && distance < bestDistance) {
                best = corner
                bestDistance = distance
            }
        }
        return best
    }

    private fun atHome(others: List<Sticker>, held: Sticker, home: Dock?, corner: Corner, resized: Boolean): Boolean {
        if (home?.corner != corner) return false
        val mine = held.copy(dock = home.copy(rank = home.rank - 0.5f))
        val place = slots(corner, docked(others, corner) + mine)[held.kind] ?: return false
        // À deux doigts, le milieu des doigts dérive : on tolère davantage.
        return box(at(held, place.first, place.second))!!.contains(cx(held), cy(held), if (resized) ZONE else PILE_PAD)
    }

    /** Le rang d'une règle qui entre dans `corner` : sur la rangée, la place la plus proche ; ailleurs, au bout. */
    private fun rank(others: List<Sticker>, held: Sticker, corner: Corner, home: Dock?, resized: Boolean): Float {
        if (held.kind !is StickerKind.OfRule) return 0f
        if (resized && atHome(others, held, home, corner, true)) return home!!.rank - 0.5f
        val items = docked(others, corner)
        val rules = items.filter { it.kind is StickerKind.OfRule }.sortedBy { it.dock?.rank ?: 0f }
            .mapIndexed { i, s -> s.copy(dock = Dock(corner, i.toFloat())) }
        val pile = items.filter { it.kind !is StickerKind.OfRule } + rules
        var best = rules.size
        val places = slots(corner, pile)
        val row = rules.mapNotNull { s -> places[s.kind]?.let { box(at(s, it.first, it.second)) } }.reduceOrNull(Box::union)
        if (row?.contains(cx(held), cy(held), PILE_PAD) == true) {
            var distance = Float.MAX_VALUE
            for (i in 0..rules.size) {
                val p = slots(corner, pile + held.copy(dock = Dock(corner, i - 0.5f))).getValue(held.kind)
                val d = hypot(p.first - cx(held), p.second - cy(held))
                if (d < distance - 0.01f) {
                    distance = d
                    best = i
                }
            }
        }
        return best - 0.5f
    }

    /**
     * À l'ouverture d'un bloc, rien n'est enregistré : un autocollant droit qui est, à 1 dp près, à sa place de pile est
     * rangé. L'ordre des règles se lit à partir du coin, rangée après rangée.
     */
    fun deduce(list: List<Sticker>): List<Sticker> {
        val found = HashMap<StickerKind, Dock>()
        for (corner in Corner.values()) {
            val ex = if (corner.right) width else 0f
            val ey = if (corner.bottom) height else 0f
            fun ranked(items: List<Sticker>): List<Sticker> {
                var row = 0
                var last = Float.NaN
                val rows = items.sortedBy { abs(cy(it) - ey) }.map { s ->
                    val d = abs(cy(s) - ey)
                    if (d - last > 2f) row++
                    last = d
                    s to row
                }
                return rows.sortedWith(compareBy({ it.second }, { abs(cx(it.first) - ex) }))
                    .mapIndexed { i, (s, _) -> s.copy(dock = Dock(corner, i.toFloat())) }
            }
            var pile = emptyList<Sticker>()
            var changed = true
            while (changed) {
                changed = false
                for (s in list) {
                    if (s.kind in found || pile.any { it.kind == s.kind } || s.rotation != 0f || size(s.kind) == null) continue
                    val next = ranked(pile + s)
                    val places = slots(corner, next)
                    if (next.all { abs(places.getValue(it.kind).first - cx(it)) < 1f && abs(places.getValue(it.kind).second - cy(it)) < 1f }) {
                        pile = next
                        changed = true
                    }
                }
            }
            for (s in pile) found[s.kind] = s.dock!!
        }
        return arrange(list.map { it.copy(dock = found[it.kind]) }).first
    }

    /**
     * Le rangement d'un autocollant neuf : le nom et la cotation en haut à gauche, le texte libre en bas à droite, une
     * règle au bout de la rangée qui en compte le plus (à défaut en bas à droite).
     */
    fun defaultDock(kind: StickerKind, placed: List<Sticker>): Dock = when (kind) {
        StickerKind.Name, StickerKind.Grade -> Dock(Corner.TOP_LEFT)
        StickerKind.Note -> Dock(Corner.BOTTOM_RIGHT)
        is StickerKind.OfRule -> {
            fun rules(c: Corner) = docked(placed, c).filter { it.kind is StickerKind.OfRule }
            val corner = listOf(Corner.BOTTOM_RIGHT, Corner.BOTTOM_LEFT, Corner.TOP_RIGHT, Corner.TOP_LEFT).maxByOrNull { rules(it).size }!!
            Dock(corner, rules(corner).size.toFloat())
        }
    }

    // ---- Le placement libre ----

    private class Candidate(val d: Float, val catch: Catch, val guide: (Box) -> Guide)

    /** Les repères à moins de `reach` de `held` ; les deux axes sont indépendants, le plus proche gagne. */
    fun snap(held: Sticker, others: List<Sticker>, reach: Float): Snap {
        val b = box(held) ?: return Snap(0f, 0f, emptyList(), emptySet())
        val gap = StickerSpec.GAP * held.scale
        val delta = floatArrayOf(0f, 0f)
        val chosen = ArrayList<Candidate>()
        for (a in 0..1) {
            val o2 = 1 - a
            val length = if (a == 0) width else height
            val span = if (a == 0) height else width
            val found = ArrayList<Candidate>()
            fun add(d: Float, catch: Catch, guide: (Box) -> Guide) {
                if (abs(d) <= reach) found.add(Candidate(d, catch, guide))
            }
            fun margin(pos: Float, side: Float) = add(pos - side, Catch(CatchType.MARGIN, a, at = pos)) { Guide.Line(a, pos, 0f, span) }
            margin(StickerSpec.MARGIN, b.lo(a))
            margin(length - StickerSpec.MARGIN, b.hi(a))
            add(length / 2 - b.mid(a), Catch(CatchType.AXIS, a)) { Guide.Line(a, length / 2, 0f, span) }
            for (s in others) {
                val o = box(s) ?: continue
                // On ne s'aligne que sur ses voisins.
                if (max(o.lo(o2) - b.hi(o2), b.lo(o2) - o.hi(o2)) > NEAR) continue
                fun align(d: Float, type: CatchType, pos: Float) = add(d, Catch(type, a, s.kind)) { f ->
                    Guide.Line(a, pos, min(f.lo(o2), o.lo(o2)), max(f.hi(o2), o.hi(o2)))
                }
                align(o.lo(a) - b.lo(a), CatchType.EDGE_LOW, o.lo(a))
                align(o.hi(a) - b.hi(a), CatchType.EDGE_HIGH, o.hi(a))
                align(o.mid(a) - b.mid(a), CatchType.CENTRE, o.mid(a))
                if (min(b.hi(o2), o.hi(o2)) - max(b.lo(o2), o.lo(o2)) <= 0f) continue
                fun middle(f: Box) = (max(f.lo(o2), o.lo(o2)) + min(f.hi(o2), o.hi(o2))) / 2
                add(o.hi(a) + gap - b.lo(a), Catch(CatchType.STEP, a, s.kind)) { f -> Guide.Step(a, o.hi(a), f.lo(a), middle(f)) }
                add(o.lo(a) - gap - b.hi(a), Catch(CatchType.STEP, a, s.kind)) { f -> Guide.Step(a, f.hi(a), o.lo(a), middle(f)) }
            }
            val nearest = found.minOfOrNull { abs(it.d) } ?: continue
            val best = found.filter { abs(it.d) - nearest < SAME }.minByOrNull { it.catch.type.ordinal }!!
            delta[a] = best.d
            val same = found.filter { abs(it.d - best.d) < SAME }
            // Même taille, centres alignés : un seul trait, celui des centres.
            chosen += same.filter { c ->
                val edge = c.catch.type == CatchType.EDGE_LOW || c.catch.type == CatchType.EDGE_HIGH
                !edge || same.none { it.catch.type == CatchType.CENTRE && it.catch.other == c.catch.other }
            }
        }
        val f = b.moved(delta[0], delta[1])
        val guides = ArrayList<Guide>()
        for (c in chosen) {
            val g = c.guide(f)
            if (g is Guide.Line) {
                val i = guides.indexOfFirst { it is Guide.Line && it.axis == g.axis && abs(it.pos - g.pos) < SAME }
                if (i >= 0) {
                    val old = guides[i] as Guide.Line
                    guides[i] = old.copy(from = min(old.from, g.from), to = max(old.to, g.to))
                    continue
                }
            }
            if (g !in guides) guides.add(g)
        }
        return Snap(delta[0], delta[1], guides, chosen.mapTo(HashSet()) { it.catch })
    }

    // ---- Un pas du geste ----

    /**
     * `raw` est l'autocollant tenu, là où les doigts le mettent. Le coin passe avant les repères : dedans, il suit le doigt
     * et la pile lui fait de la place ; ailleurs il accroche, sauf s'il va vite (`fast`) ou survole la corbeille (`trash`).
     * `home` : son rangement quand on l'a pris ; `resized` : le geste a eu deux doigts ; `turning` : il les a encore.
     */
    fun drag(
        stickers: List<Sticker>, raw: Sticker, home: Dock?, resized: Boolean, turning: Boolean,
        trash: Boolean, fast: Boolean, reach: Float,
    ): DragStep {
        val others = stickers.filter { it.kind != raw.kind }
        var held = raw.copy(dock = null)
        val corner = if (trash) null else zone(others, held, home, resized)
        if (corner != null) held = held.copy(dock = Dock(corner, rank(others, held, corner, home, resized)))
        val (arranged, slot) = arrange(stickers.map { if (it.kind == held.kind) held else it }, held.kind)
        held = arranged.first { it.kind == held.kind }
        var guides = emptyList<Guide>()
        var catches = emptySet<Catch>()
        if (corner != null) catches = setOf(Catch(CatchType.CORNER, corner.ordinal))
        else if (!trash && !fast) {
            val snap = snap(held, arranged.filter { it.kind != held.kind }, reach)
            held = at(held, cx(held) + snap.dx, cy(held) + snap.dy)
            guides = snap.guides
            catches = snap.catches
            val half = (size(held.kind)?.w ?: 0f) * held.scale / 2 + TURN_OVERHANG
            if (turning && held.rotation % 90f == 0f) {
                guides = guides + Guide.Turn(cx(held), cy(held), held.rotation, half)
                catches = catches + Catch(CatchType.TURN, at = held.rotation)
            }
        }
        return DragStep(arranged.map { if (it.kind == held.kind) held else it }, held, corner, slot, guides, catches)
    }

    /**
     * Au lâcher : l'autocollant passe devant, puis rejoint sa place s'il est rangé, ou reste dans la photo.
     * `stickers` et `held` : ceux du dernier pas.
     */
    fun release(stickers: List<Sticker>, held: Sticker): List<Sticker> {
        val last = if (held.dock != null) held else held.copy(x = held.x.coerceIn(0f, 1f), y = held.y.coerceIn(0f, 1f))
        return arrange(stickers.filter { it.kind != held.kind } + last).first
    }

    /** Ce qui reste quand `kind` part à la corbeille : la pile se referme. */
    fun remove(stickers: List<Sticker>, kind: StickerKind) = arrange(stickers.filter { it.kind != kind }).first

    companion object {
        const val ZONE = 56f            // de l'angle de l'autocollant aux deux bords, pour entrer dans un coin
        const val NEAR = 64f            // au-delà, un autre autocollant n'attire pas
        const val TURN_SNAP = 4f        // degrés
        private const val PILE_PAD = 12f
        private const val TURN_OVERHANG = 16f
        private const val SAME = 0.05f  // deux écarts égaux au bruit des flottants près

        /** La rotation, ramenée à l'angle droit voisin quand elle en est proche. */
        fun snapRotation(degrees: Float): Float {
            val right = (degrees / 90f).roundToInt() * 90f
            return if (abs(degrees - right) < TURN_SNAP) Sticker.turn(right) + 0f else degrees
        }
    }
}
