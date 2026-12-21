package fr.pwall

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BlocFileTest {
    private val photo = byteArrayOf(1, 2, 3, 4, 5)
    private val square = floatArrayOf(10f, 10f, 50f, 10f, 50f, 50f, 10f, 50f)

    private fun zip(vararg files: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, data) in files) {
                z.putNextEntry(ZipEntry(name))
                z.write(data)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun read(bytes: ByteArray) = BlocFile.read(ByteArrayInputStream(bytes))

    private fun withJson(json: String) = zip("photo.jpg" to photo, "bloc.json" to json.toByteArray())

    private fun rejected(bytes: ByteArray, part: String = "n'est pas un bloc") {
        try {
            read(bytes)
            fail("accepté")
        } catch (e: BlocFile.Invalid) {
            assertTrue(e.message, e.message!!.contains(part))
        }
    }

    @Test
    fun roundTrip() {
        val out = ByteArrayOutputStream()
        val holds = listOf(
            BlocFile.Entry(Role.START, square),
            BlocFile.Entry(Role.FINISH, floatArrayOf(1.26f, 2.34f, 100f, 2f, 50f, 99.94f)),
        )
        BlocFile.write(out, photo, 640, 480, holds)
        val c = read(out.toByteArray())
        assertArrayEquals(photo, c.photo)
        assertEquals(640, c.width)
        assertEquals(480, c.height)
        assertEquals(2, c.holds.size)
        assertEquals(Role.START, c.holds[0].role)
        assertArrayEquals(square, c.holds[0].points, 0f)
        assertEquals(Role.FINISH, c.holds[1].role)
        assertArrayEquals(floatArrayOf(1.3f, 2.3f, 100f, 2f, 50f, 99.9f), c.holds[1].points, 0.001f)
    }

    @Test
    fun unknownKeysAreIgnored() {
        val c = read(withJson("""{"format":1,"name":"Bleu \"7A\"","grade":{"v":[1,2,null,true]},"width":100,"height":80,
            "holds":[{"role":"HAND","extra":1,"points":[0,0,10,0,10,10]}],"rules":"x"}"""))
        assertEquals(1, c.holds.size)
        assertEquals(Role.HAND, c.holds[0].role)
    }

    @Test
    fun entriesOtherThanTheTwoAreIgnored() {
        val json = """{"format":1,"width":100,"height":100,"holds":[]}"""
        val c = read(zip("../evil" to byteArrayOf(9), "photo.jpg" to photo, "bloc.json" to json.toByteArray()))
        assertArrayEquals(photo, c.photo)
    }

    @Test
    fun coordinatesAreClamped() {
        val c = read(withJson("""{"format":1,"width":100,"height":80,"holds":[{"role":"FOOT","points":[-5,200,50,40,120,-1]}]}"""))
        assertArrayEquals(floatArrayOf(0f, 80f, 50f, 40f, 100f, 0f), c.holds[0].points, 0f)
    }

    @Test
    fun futureFormatIsRejected() {
        rejected(withJson("""{"format":2,"width":100,"height":100,"holds":[]}"""), "plus récente")
    }

    @Test
    fun garbageIsRejected() {
        rejected(ByteArray(0))
        rejected("not a zip at all".toByteArray())
        rejected(zip("photo.jpg" to photo))
        rejected(zip("bloc.json" to "{}".toByteArray()))
        rejected(withJson("{not json"))
        rejected(withJson("[1,2]"))
        rejected(withJson("""{"format":1,"width":100,"height":100,"holds":[]} trailing"""))
        rejected(withJson("""{"format":1,"width":0,"height":10,"holds":[]}"""))
    }

    @Test
    fun badHoldsAreRejected() {
        fun hold(h: String) = withJson("""{"format":1,"width":100,"height":100,"holds":[$h]}""")
        rejected(hold("""{"role":"HAND","points":[0,0,10,0,10,10,5]}"""))   // nombre impair
        rejected(hold("""{"role":"HAND","points":[0,0,10,0]}"""))          // moins de 3 points
        rejected(hold("""{"role":"JOKER","points":[0,0,10,0,10,10]}"""))
        rejected(hold("""{"role":"HAND","points":[0,0,10,0,"a",10]}"""))
        rejected(hold("""{"points":[0,0,10,0,10,10]}"""))
    }

    @Test
    fun photoSideBounds() {
        fun sized(w: Int, h: Int) = withJson("""{"format":1,"width":$w,"height":$h,"holds":[]}""")
        val c = read(sized(BlocFile.MAX_FILE_SIDE, BlocFile.MIN_SIDE))
        assertEquals(BlocFile.MAX_FILE_SIDE, c.width)
        assertEquals(BlocFile.MIN_SIDE, c.height)
        rejected(sized(BlocFile.MAX_FILE_SIDE + 1, 100), "photo trop grande")
        rejected(sized(100, 40_000), "photo trop grande")
        rejected(sized(BlocFile.MIN_SIDE - 1, 100))
        rejected(sized(100, 1))
    }

    @Test
    fun pointsFollowAReducedPhoto() {
        val pts = floatArrayOf(100f, 200f, 4000f, 3000f)
        assertArrayEquals(floatArrayOf(50f, 100f, 2000f, 1500f), BlocFile.scaled(pts, 0.5f), 0f)
        assertSame(pts, BlocFile.scaled(pts, 1f))
    }

    @Test
    fun metaRoundTrip() {
        val meta = BlocMeta("Le \"toit\" \\ d'Élo\n🙂", Grade(GradeSystem.FONT, "6b+"), setOf(Rule.NO_FOOT, Rule.LOOP), "départ assis\ttalon")
        val out = ByteArrayOutputStream()
        BlocFile.write(out, photo, 640, 480, listOf(BlocFile.Entry(Role.START, square)), meta)
        val m = read(out.toByteArray()).meta
        assertEquals(meta.name, m.name)
        assertEquals(meta.grade, m.grade)
        assertEquals(meta.rules, m.rules)
        assertEquals(meta.note, m.note)
    }

    @Test
    fun metaIsOptionalAndTolerant() {
        val base = """{"format":1,"width":100,"height":100,"holds":[]"""
        assertTrue(read(withJson("$base}")).meta.isEmpty)
        val m = read(withJson("""$base,"name":12,"grade":{"system":"FONT","value":"12z"},"rules":["NO_FOOT","VOLER",3],"note":"ok"}""")).meta
        assertEquals("", m.name)
        assertEquals(null, m.grade)
        assertEquals(setOf(Rule.NO_FOOT), m.rules)
        assertEquals("ok", m.note)
        assertEquals(Grade(GradeSystem.COLOR, "bleu-3"), read(withJson("""$base,"grade":{"system":"COLOR","value":"bleu-3"}}""")).meta.grade)
    }

    @Test
    fun boobyTrappedArchiveIsRejected() {
        val json = """{"format":1,"width":100,"height":100,"holds":[]}""".toByteArray()
        val photo = "photo.jpg" to byteArrayOf(1, 2, 3)
        // Une entrée ignorée énorme avant les nôtres.
        rejected(zip("bombe" to ByteArray(BlocFile.MAX_SKIPPED + 1), photo, "bloc.json" to json))
        // Trop d'entrées.
        val many = (0..BlocFile.MAX_ENTRIES).map { "x$it" to byteArrayOf(0) }.toTypedArray()
        rejected(zip(*many, photo, "bloc.json" to json))
        // Ce qui suit nos deux entrées n'est jamais lu.
        read(zip(photo, "bloc.json" to json, "bombe" to ByteArray(BlocFile.MAX_SKIPPED + 1)))
    }

    @Test
    fun oversizedPhotoIsRejected() {
        val big = ByteArray(BlocFile.MAX_PHOTO + 1)
        rejected(zip("photo.jpg" to big, "bloc.json" to """{"format":1,"width":100,"height":100,"holds":[]}""".toByteArray()))
    }
}
