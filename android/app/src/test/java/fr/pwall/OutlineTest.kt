package fr.pwall

import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutlineTest {
    private fun grid(w: Int, h: Int, f: (Int, Int) -> Boolean) = BooleanArray(w * h) { f(it % w, it / w) }

    private fun area(p: FloatArray): Double {
        var s = 0.0
        val n = p.size / 2
        for (i in 0 until n) {
            val j = (i + 1) % n
            s += p[2 * i].toDouble() * p[2 * j + 1] - p[2 * j].toDouble() * p[2 * i + 1]
        }
        return abs(s) / 2
    }

    @Test
    fun discIsRoundAndSameArea() {
        val g = grid(100, 100) { x, y -> hypot(x + 0.5 - 50, y + 0.5 - 50) <= 40 }
        val o = Outline.trace(g, 100, 100)
        assertNotNull(o)
        assertEquals(Math.PI * 1600, area(o!!), Math.PI * 1600 * 0.04)
        for (i in 0 until o.size / 2) assertEquals(40.0, hypot(o[2 * i] - 50.0, o[2 * i + 1] - 50.0), 2.0)
    }

    @Test
    fun keepsOnlyLargestBlob() {
        val g = grid(100, 100) { x, y -> (x in 10..59 && y in 10..59) || (x in 80..84 && y in 80..84) }
        val o = Outline.trace(g, 100, 100)!!
        for (i in 0 until o.size / 2) assertTrue(o[2 * i] <= 61f && o[2 * i + 1] <= 61f)
    }

    @Test
    fun emptyGridGivesNull() {
        assertNull(Outline.trace(BooleanArray(100), 10, 10))
    }

    @Test
    fun containsCentreNotOutside() {
        val g = grid(100, 100) { x, y -> hypot(x + 0.5 - 50, y + 0.5 - 50) <= 40 }
        val o = Outline.trace(g, 100, 100)!!
        assertTrue(Outline.contains(o, 50f, 50f))
        assertFalse(Outline.contains(o, 95f, 95f))
    }

    @Test
    fun closeBridgesASmallGap() {
        val w = 60
        val h = 40
        val grid = BooleanArray(w * h)
        for (y in 10 until 30) for (x in 10 until 28) grid[y * w + x] = true
        for (y in 10 until 30) for (x in 31 until 50) grid[y * w + x] = true   // interstice de 3 cases
        val apart = Outline.trace(grid, w, h)!!
        assertFalse(Outline.contains(apart, 15f, 20f))                          // seule la plus grande tache (celle de droite) est gardée
        val joined = Outline.trace(Outline.close(grid, w, h, 3), w, h)!!
        assertTrue(Outline.contains(joined, 15f, 20f))
        assertTrue(Outline.contains(joined, 45f, 20f))
        assertEquals(40f * 20f, Outline.area(joined), 40f * 20f * 0.12f)       // fermée, pas grossie
    }

    @Test
    fun countsPieces() {
        assertEquals(0, Outline.pieces(grid(10, 10) { _, _ -> false }, 10, 10))
        assertEquals(1, Outline.pieces(grid(10, 10) { x, y -> x in 2..5 && y in 2..5 }, 10, 10))
        assertEquals(2, Outline.pieces(grid(10, 10) { x, y -> (x in 0..2 && y in 0..2) || (x in 6..8 && y in 6..8) }, 10, 10))
        // en diagonale : pas 4-connexes
        assertEquals(2, Outline.pieces(grid(4, 4) { x, y -> x == y && x < 2 }, 4, 4))
    }

    @Test
    fun closeDoesNotBridgeFarSquares() {
        val g = grid(200, 100) { x, y -> (x in 10..39 && y in 30..59) || (x in 160..189 && y in 30..59) }
        assertEquals(2, Outline.pieces(Outline.close(g, 200, 100, 8), 200, 100))
    }

    @Test
    fun closeBridgesNearSquares() {
        val g = grid(200, 100) { x, y -> (x in 10..39 && y in 30..59) || (x in 45..74 && y in 30..59) }
        assertEquals(1, Outline.pieces(Outline.close(g, 200, 100, 8), 200, 100))
    }
}
