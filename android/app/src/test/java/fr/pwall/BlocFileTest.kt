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
        val meta = BlocMeta("Le \"toit\" \\ d'Élo\n🙂", Grade(GradeSystem.FONT, "6B+"), setOf(Rule.NO_FOOT, Rule.LOOP), "départ assis\ttalon")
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
    fun gradesAreNormalized() {
        val base = """{"format":1,"width":100,"height":100,"holds":[]"""
        fun grade(system: String, value: String) = read(withJson("""$base,"grade":{"system":"$system","value":"$value"}}""")).meta.grade
        assertEquals(Grade(GradeSystem.FONT, "6B+"), grade("FONT", "6b+"))
        assertEquals(Grade(GradeSystem.FONT, "6B+"), grade("FONT", "6B+"))
        assertEquals(Grade(GradeSystem.V, "V4"), grade("V", "v4"))
        assertEquals(null, grade("FONT", "V4"))
    }

    @Test
    fun colorWithoutLevel() {
        val bleu = Grade(GradeSystem.COLOR, "bleu")
        assertEquals("Bleu", bleu.display)
        assertEquals(null, bleu.level)
        assertEquals("Bleu 3", Grade(GradeSystem.COLOR, "bleu-3").display)
        assertEquals(3, Grade(GradeSystem.COLOR, "bleu-3").level)
        assertEquals("6B+", Grade(GradeSystem.FONT, "6B+").display)
        val out = ByteArrayOutputStream()
        BlocFile.write(out, photo, 640, 480, emptyList(), BlocMeta(grade = bleu))
        assertEquals(bleu, read(out.toByteArray()).meta.grade)
        val base = """{"format":1,"width":100,"height":100,"holds":[]"""
        assertEquals(null, read(withJson("""$base,"grade":{"system":"COLOR","value":"bleu-6"}}""")).meta.grade)
        assertEquals(null, read(withJson("""$base,"grade":{"system":"COLOR","value":"orange"}}""")).meta.grade)
    }

    @Test
    fun rulesAreFilteredAndExclusive() {
        val base = """{"format":1,"width":100,"height":100,"holds":[]"""
        // « FEET_FOLLOW » (ancienne règle) est inconnue ; pieds libres et sans pied ne se posent pas ensemble.
        val m = read(withJson("""$base,"rules":["FEET_FOLLOW","NO_FOOT","FEET_OPEN","UP_DOWN"]}""")).meta
        assertEquals(setOf(Rule.NO_FOOT, Rule.UP_DOWN), m.rules)
        assertEquals(setOf(Rule.FEET_OPEN), BlocMeta(rules = setOf(Rule.NO_FOOT)).withRule(Rule.FEET_OPEN).rules)
    }

    @Test
    fun stickersRoundTrip() {
        val stickers = listOf(
            Sticker(StickerKind.Name, 0.261f, 0.067f),
            Sticker(StickerKind.Grade, 0.178f, 0.17f, 1.5f, -12.5f),
            Sticker(StickerKind.OfRule(Rule.SIT_START), 0.8f, 0.949f, compact = true),   // une règle est toujours une icône seule
            Sticker(StickerKind.OfRule(Rule.NO_MATCH), 0.787f, 0.866f, compact = true),
            Sticker(StickerKind.Note, 0.7f, 0.783f, 0.8f, 90f),
        )
        val out = ByteArrayOutputStream()
        BlocFile.write(out, photo, 640, 480, emptyList(), BlocMeta(), stickers)
        val back = read(out.toByteArray()).stickers
        assertEquals(stickers.size, back.size)
        for ((a, b) in stickers.zip(back)) {
            assertEquals(a.kind, b.kind)
            assertEquals(a.x, b.x, 0.0001f)
            assertEquals(a.y, b.y, 0.0001f)
            assertEquals(a.scale, b.scale, 0.001f)
            assertEquals(a.rotation, b.rotation, 0.05f)
            assertEquals(a.compact, b.compact)
        }
    }

    @Test
    fun stickersAreOptionalAndTolerant() {
        val base = """{"format":1,"width":100,"height":100,"holds":[]"""
        assertTrue(read(withJson("$base}")).stickers.isEmpty())
        assertTrue(read(withJson("""$base,"stickers":"non"}""")).stickers.isEmpty())
        val s = read(withJson(
            """$base,"stickers":[
                {"kind":"name","x":2,"y":-1,"scale":9,"rotation":450},
                {"kind":"name","x":0.5,"y":0.5},
                {"kind":"hologramme","x":0.5,"y":0.5},
                {"kind":"rule","rule":"VOLER","x":0.5,"y":0.5},
                {"kind":"rule","x":0.5,"y":0.5},
                {"kind":"grade","x":"a","y":0.5},
                {"kind":"grade","y":0.5},
                12, null,
                {"kind":"rule","rule":"LOOP","x":0.4,"y":0.6,"scale":0.1,"compact":true},
                {"kind":"note","x":0.3,"y":0.3,"compact":true}
            ]}""",
        )).stickers
        assertEquals(3, s.size)
        assertEquals(StickerKind.Name, s[0].kind)
        assertEquals(1f, s[0].x, 0f)
        assertEquals(0f, s[0].y, 0f)
        assertEquals(Sticker.MAX_SCALE, s[0].scale, 0f)
        assertEquals(90f, s[0].rotation, 0.001f)
        assertEquals(StickerKind.OfRule(Rule.LOOP), s[1].kind)
        assertEquals(Sticker.MIN_SCALE, s[1].scale, 0f)
        assertTrue(s[1].compact)
        assertEquals(StickerKind.Note, s[2].kind)
        assertEquals(false, s[2].compact)
    }

    @Test
    fun stickerStyleRoundTrip() {
        for (style in 0 until Sticker.STYLE_COUNT) {
            val out = ByteArrayOutputStream()
            BlocFile.write(out, photo, 640, 480, emptyList(), stickerStyle = style)
            assertEquals(style, read(out.toByteArray()).stickerStyle)
        }
    }

    @Test
    fun stickerStyleIsOptionalAndTolerant() {
        val base = """{"format":1,"width":100,"height":100,"holds":[]"""
        assertEquals(0, read(withJson("$base}")).stickerStyle)
        for (bad in listOf("3", "-1", "1.5", "1e99", "\"1\"", "null", "true", "[1]")) {
            assertEquals(bad, 0, read(withJson("""$base,"stickerStyle":$bad}""")).stickerStyle)
        }
        assertEquals(2, read(withJson("""$base,"stickerStyle":2}""")).stickerStyle)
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
