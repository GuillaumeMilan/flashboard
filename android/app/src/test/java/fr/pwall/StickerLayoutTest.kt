package fr.pwall

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StickerLayoutTest {
    private val name = StickerKind.Name
    private val grade = StickerKind.Grade
    private val note = StickerKind.Note
    private val a = StickerKind.OfRule(Rule.NO_FOOT)
    private val b = StickerKind.OfRule(Rule.SIT_START)
    private val c = StickerKind.OfRule(Rule.LOOP)
    private val d = StickerKind.OfRule(Rule.NO_MATCH)

    // Photo en portrait de la maquette.
    private val w = 380f
    private val h = 507f
    private val layout = StickerLayout(w, h) { sizeOf(it) }

    private fun sizeOf(kind: StickerKind) = when (kind) {
        StickerKind.Name -> Size(150f, 40f)
        StickerKind.Grade -> Size(80f, 40f)
        StickerKind.Note -> Size(160f, 32f)
        is StickerKind.OfRule -> Size(40f, 40f)
    }

    private fun at(kind: StickerKind, x: Float, y: Float, scale: Float = 1f, rotation: Float = 0f, dock: Dock? = null) =
        Sticker(kind, x / w, y / h, scale, rotation, kind is StickerKind.OfRule, dock)

    private fun docked(kind: StickerKind, corner: Corner, rank: Int = 0) = at(kind, 0f, 0f, dock = Dock(corner, rank.toFloat()))

    private fun List<Sticker>.of(kind: StickerKind) = first { it.kind == kind }

    private fun assertAt(x: Float, y: Float, s: Sticker) {
        assertEquals(x, s.x * w, 0.02f)
        assertEquals(y, s.y * h, 0.02f)
    }

    private fun drag(stickers: List<Sticker>, raw: Sticker, home: Dock? = null, resized: Boolean = false, trash: Boolean = false, fast: Boolean = false) =
        layout.drag(stickers, raw, home, resized, false, trash, fast, 6f)

    @Test
    fun marginCatchesWithinReachAndReleasesBeyond() {
        // Bord gauche à 17 dp : à 5 dp de la marge.
        val near = layout.snap(at(a, 37f, 200f), emptyList(), 6f)
        assertEquals(-5f, near.dx, 0.01f)
        assertEquals(listOf<Guide>(Guide.Line(0, 12f, 0f, h)), near.guides)
        val far = layout.snap(at(a, 39f, 200f), emptyList(), 6f)
        assertEquals(0f, far.dx, 0f)
        assertTrue(far.guides.isEmpty())
    }

    @Test
    fun centralAxes() {
        val s = layout.snap(at(a, 193f, 250f), emptyList(), 6f)
        assertEquals(-3f, s.dx, 0.01f)
        assertEquals(3.5f, s.dy, 0.01f)
        assertEquals(2, s.guides.size)
    }

    @Test
    fun rotatedStickerSnapsByItsUprightBox() {
        // Tourné d'un quart de tour, le nom occupe 40 × 150.
        val s = layout.snap(at(name, 35f, 200f, rotation = 90f), emptyList(), 6f)
        assertEquals(-3f, s.dx, 0.01f)
    }

    @Test
    fun cornerCatch() {
        val inside = drag(listOf(at(a, 200f, 200f)), at(a, 76f, 76f))
        assertEquals(Corner.TOP_LEFT, inside.corner)
        assertEquals(32f to 32f, inside.slot)
        assertAt(76f, 76f, inside.held)   // il suit le doigt jusqu'au lâcher
        assertTrue(inside.guides.isEmpty())
        assertNull(drag(listOf(at(a, 200f, 200f)), at(a, 77f, 76f)).corner)
    }

    @Test
    fun releaseSlidesIntoTheSlotAndComesToFront() {
        val list = listOf(at(a, 200f, 200f), at(b, 100f, 200f))
        val step = drag(list, at(a, 340f, 470f))
        val out = layout.release(step.stickers, step.held)
        assertEquals(a, out.last().kind)
        assertAt(348f, 475f, out.of(a))
        assertEquals(Corner.BOTTOM_RIGHT, out.of(a).dock?.corner)
    }

    @Test
    fun rotatedStickerNeverDocks() {
        assertNull(drag(listOf(at(name, 200f, 200f)), at(name, 90f, 35f, rotation = 5f)).corner)
    }

    @Test
    fun tieGoesToMarginThenAxisThenSticker() {
        // Le bord de l'autre est à 14 : à égale distance (1 dp) de la marge à 12 et de lui.
        val other = at(b, 34f, 150f)
        val s = layout.snap(at(a, 33f, 200f), listOf(other), 6f)
        assertEquals(-1f, s.dx, 0.01f)
        assertTrue(Catch(CatchType.MARGIN, 0, at = 12f) in s.catches)
        // Un voisin centré à 192, l'axe à 190 : l'autocollant à 191 est à 1 dp des deux.
        val axis = layout.snap(at(a, 191f, 200f), listOf(at(b, 192f, 150f)), 6f)
        assertEquals(-1f, axis.dx, 0.01f)
    }

    @Test
    fun alignsOnNeighboursOnly() {
        val near = layout.snap(at(a, 103f, 200f), listOf(at(b, 100f, 297f)), 6f)
        assertEquals(-3f, near.dx, 0.01f)
        // Un seul trait, celui des centres, entre les deux autocollants seulement.
        assertEquals(listOf<Guide>(Guide.Line(0, 100f, 180f, 317f)), near.guides)
        // 65 dp de vide entre les deux.
        assertEquals(0f, layout.snap(at(a, 103f, 200f), listOf(at(b, 100f, 305f)), 6f).dx, 0f)
    }

    @Test
    fun stepOfEightNextToANeighbour() {
        val s = layout.snap(at(a, 151f, 150f), listOf(at(b, 100f, 150f)), 6f)
        assertEquals(-3f, s.dx, 0.01f)
        assertTrue(s.guides.any { it == Guide.Step(0, 120f, 128f, 150f) })
    }

    @Test
    fun noSnapWhenFastOrOverTrash() {
        val list = listOf(at(a, 200f, 200f))
        assertAt(33f, 200f, drag(list, at(a, 33f, 200f), fast = true).held)
        assertAt(33f, 200f, drag(list, at(a, 33f, 200f), trash = true).held)
        assertAt(32f, 200f, drag(list, at(a, 33f, 200f)).held)
    }

    @Test
    fun pileSlotsInEachCorner() {
        val items = listOf(name, grade, note, a, b)
        fun arranged(corner: Corner) = layout.arrange(items.map { docked(it, corner, if (it == b) 1 else 0) }).first
        arranged(Corner.TOP_LEFT).let {
            assertAt(87f, 32f, it.of(name)); assertAt(52f, 80f, it.of(grade)); assertAt(92f, 124f, it.of(note))
            assertAt(32f, 168f, it.of(a)); assertAt(80f, 168f, it.of(b))
        }
        arranged(Corner.TOP_RIGHT).let {
            assertAt(293f, 32f, it.of(name)); assertAt(328f, 80f, it.of(grade))
            assertAt(348f, 168f, it.of(a)); assertAt(300f, 168f, it.of(b))
        }
        arranged(Corner.BOTTOM_LEFT).let {
            assertAt(32f, 475f, it.of(a)); assertAt(80f, 475f, it.of(b))
            assertAt(92f, 431f, it.of(note)); assertAt(52f, 387f, it.of(grade)); assertAt(87f, 339f, it.of(name))
        }
        arranged(Corner.BOTTOM_RIGHT).let {
            assertAt(348f, 475f, it.of(a)); assertAt(300f, 475f, it.of(b))
            assertAt(288f, 431f, it.of(note)); assertAt(293f, 339f, it.of(name))
        }
    }

    @Test
    fun insertionInARuleRow() {
        val list = layout.arrange(listOf(docked(a, Corner.BOTTOM_RIGHT, 0), docked(b, Corner.BOTTOM_RIGHT, 1), at(c, 100f, 100f))).first
        // Lâchée entre les deux.
        val between = drag(list, at(c, 320f, 474f))
        assertEquals(1f, between.held.dock?.rank)
        assertAt(300f, 475f, between.stickers.of(c).copy(x = between.slot!!.first / w, y = between.slot!!.second / h))
        assertAt(252f, 475f, between.stickers.of(b))
        // Ailleurs dans le coin : au bout.
        val end = drag(list, at(c, 350f, 440f))
        assertEquals(2f, end.held.dock?.rank)
    }

    @Test
    fun pileMakesRoomThenClosesUp() {
        val list = layout.arrange((listOf(a, b, c)).mapIndexed { i, k -> docked(k, Corner.BOTTOM_RIGHT, i) }).first
        val home = list.of(b).dock
        val out = drag(list, at(b, 200f, 250f), home)
        assertNull(out.held.dock)
        assertAt(300f, 475f, out.stickers.of(c))
        val removed = layout.remove(list, a)
        assertAt(348f, 475f, removed.of(b))
        assertAt(300f, 475f, removed.of(c))
    }

    @Test
    fun resizingTheEndOfARowStaysDocked() {
        val list = layout.arrange(listOf(a, b, c).mapIndexed { i, k -> docked(k, Corner.BOTTOM_RIGHT, i) }).first
        val end = list.of(c)
        val step = drag(list, at(c, end.x * w - 10f, end.y * h - 10f, scale = 1.6f), end.dock, resized = true)
        assertEquals(Corner.BOTTOM_RIGHT, step.corner)
        assertEquals(2f, step.held.dock?.rank)
        val middle = list.of(b)
        val grown = drag(list, at(b, middle.x * w, middle.y * h, scale = 2f), middle.dock, resized = true)
        assertEquals(1f, grown.held.dock?.rank)
        assertAt(212f, 455f, grown.stickers.of(c))   // la règle agrandie (80 dp) pousse la suivante et recentre la rangée
    }

    @Test
    fun rowWrapsInward() {
        val rules = Rule.values().map { StickerKind.OfRule(it) }
        val narrow = StickerLayout(200f, h) { sizeOf(it) }
        // 176 dp utiles : trois règles de 40 par rangée.
        val places = narrow.slots(Corner.BOTTOM_RIGHT, rules.take(4).mapIndexed { i, k -> docked(k, Corner.BOTTOM_RIGHT, i) } + docked(note, Corner.BOTTOM_RIGHT))
        assertEquals(168f to 475f, places[rules[0]])
        assertEquals(72f to 475f, places[rules[2]])
        assertEquals(168f to 427f, places[rules[3]])
        assertEquals(383f, places.getValue(note).second, 0.01f)
    }

    /** Les positions que pose la 0.4.0 : nom et cotation en haut à gauche, règles en rangée depuis le bas à droite, texte au-dessus. */
    private val legacy = listOf(
        at(name, 87f, 32f), at(grade, 52f, 80f), at(a, 348f, 475f), at(b, 300f, 475f), at(c, 252f, 475f), at(d, 204f, 475f),
        at(note, 288f, 431f),
    )

    @Test
    fun dockDetectionOfTheDefaultPlacement() {
        val out = layout.deduce(legacy)
        assertEquals(legacy.map { it.kind }, out.map { it.kind })
        for (k in listOf(name, grade)) assertEquals(Corner.TOP_LEFT, out.of(k).dock?.corner)
        for (k in listOf(a, b, c, d, note)) assertEquals(Corner.BOTTOM_RIGHT, out.of(k).dock?.corner)
        assertEquals(listOf(0f, 1f, 2f, 3f), listOf(a, b, c, d).map { out.of(it).dock!!.rank })
        for (s in legacy) assertAt(s.x * w, s.y * h, out.of(s.kind))
    }

    @Test
    fun displacedStickersStayFree() {
        val out = layout.deduce(listOf(at(name, 89f, 32f), at(grade, 52f, 80f), at(a, 348f, 475f, rotation = 10f)))
        assertTrue(out.all { it.dock == null })
    }

    @Test
    fun deducedPileSurvivesAFileRoundTrip() {
        val items = listOf(a, b, c, d).mapIndexed { i, k -> docked(k, Corner.TOP_RIGHT, i).copy(scale = 0.9f) }
        val saved = layout.arrange(items + docked(name, Corner.TOP_RIGHT)).first
        val out = java.io.ByteArrayOutputStream()
        BlocFile.write(out, byteArrayOf(1), 380, 507, emptyList(), stickers = saved)
        val read = BlocFile.read(out.toByteArray().inputStream()).stickers
        val again = layout.deduce(read)
        for (s in saved) assertEquals(s.dock, again.of(s.kind).dock)
    }

    @Test
    fun newRuleGoesToTheFullestCorner() {
        assertEquals(Dock(Corner.BOTTOM_RIGHT, 0f), layout.defaultDock(a, emptyList()))
        val placed = listOf(docked(a, Corner.TOP_RIGHT), docked(b, Corner.TOP_RIGHT, 1), docked(c, Corner.BOTTOM_RIGHT))
        assertEquals(Dock(Corner.TOP_RIGHT, 2f), layout.defaultDock(d, placed))
        assertEquals(Dock(Corner.TOP_LEFT, 0f), layout.defaultDock(name, placed))
    }

    @Test
    fun rotationSnap() {
        assertEquals(0f, StickerLayout.snapRotation(3.9f), 0f)
        assertEquals(4f, StickerLayout.snapRotation(4f), 0f)
        assertEquals(90f, StickerLayout.snapRotation(93f), 0f)
        assertEquals(-90f, StickerLayout.snapRotation(-87f), 0f)
        assertEquals(180f, StickerLayout.snapRotation(-178f), 0f)
        assertEquals(45f, StickerLayout.snapRotation(45f), 0f)
    }

    @Test
    fun contentlessStickerTakesNoPlace() {
        val empty = StickerLayout(w, h) { if (it == name) null else sizeOf(it) }
        val out = empty.arrange(listOf(docked(name, Corner.TOP_LEFT), docked(grade, Corner.TOP_LEFT))).first
        assertAt(52f, 32f, out.of(grade))
        assertNotNull(out.of(name).dock)
    }
}
