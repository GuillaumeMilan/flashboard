package fr.pwall

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Le fichier `.fb` : un zip qui contient `photo.jpg` (la photo sans dessin) et `bloc.json` (les prises).
 * Pas de dépendance Android, pour pouvoir le tester sur la JVM ; le JSON est lu et écrit à la main.
 */
object BlocFile {
    const val FORMAT = 1
    const val MAX_PHOTO = 40 shl 20
    const val MAX_JSON = 5 shl 20
    /** Plus grand côté d'une photo : celui que l'application écrit au plus, et que la mémoire permet de dessiner. */
    const val MAX_SIDE = 2048         // côté de travail : une photo plus grande est réduite à l'ouverture
    const val MAX_FILE_SIDE = 16_384  // au-delà, la photo d'un fichier est refusée
    const val MIN_SIDE = 16
    private const val MAX_HOLDS = 1000
    const val MAX_ENTRIES = 16
    const val MAX_SKIPPED = 8 shl 20   // octets décompressés d'entrées ignorées
    private const val MAX_POINTS = 100_000

    class Entry(val role: Role, val points: FloatArray)
    class Content(val photo: ByteArray, val width: Int, val height: Int, val holds: List<Entry>, val meta: BlocMeta = BlocMeta(), val stickers: List<Sticker> = emptyList(), val stickerStyle: Int = 0)

    /** Fichier illisible : le message est montré tel quel à l'utilisateur. */
    class Invalid(message: String) : Exception(message)

    /** Nom, cotation, règles, note, autocollants et leur style ne s'écrivent que s'ils sont renseignés : un lecteur plus ancien les ignore. */
    fun write(out: OutputStream, photo: ByteArray, width: Int, height: Int, holds: List<Entry>, meta: BlocMeta = BlocMeta(), stickers: List<Sticker> = emptyList(), stickerStyle: Int = 0) {
        val json = StringBuilder("{\"format\":$FORMAT,\"width\":$width,\"height\":$height,\"holds\":[")
        for ((i, h) in holds.withIndex()) {
            if (i > 0) json.append(',')
            json.append("{\"role\":\"").append(h.role.name).append("\",\"points\":[")
            for ((j, v) in h.points.withIndex()) {
                if (j > 0) json.append(',')
                json.append(String.format(Locale.ROOT, "%.1f", v))
            }
            json.append("]}")
        }
        json.append("]")
        if (meta.name.isNotEmpty()) json.append(",\"name\":").append(quote(meta.name))
        meta.grade?.let { json.append(",\"grade\":{\"system\":\"").append(it.system.name).append("\",\"value\":").append(quote(it.value)).append("}") }
        if (meta.rules.isNotEmpty()) json.append(",\"rules\":[").append(meta.rules.joinToString(",") { "\"${it.name}\"" }).append("]")
        if (meta.note.isNotEmpty()) json.append(",\"note\":").append(quote(meta.note))
        if (stickers.isNotEmpty()) json.append(",\"stickers\":[").append(stickers.take(Sticker.MAX_COUNT).joinToString(",") { sticker(it) }).append("]")
        if (stickerStyle != 0) json.append(",\"stickerStyle\":").append(stickerStyle)
        json.append("}")
        val zip = ZipOutputStream(out)
        zip.putNextEntry(ZipEntry("photo.jpg"))
        zip.write(photo)
        zip.closeEntry()
        zip.putNextEntry(ZipEntry("bloc.json"))
        zip.write(json.toString().toByteArray(Charsets.UTF_8))
        zip.closeEntry()
        zip.finish()
    }

    fun read(input: InputStream): Content {
        var photo: ByteArray? = null
        var json: ByteArray? = null
        try {
            val zip = ZipInputStream(input)
            // Rien d'autre que ces deux entrées n'est gardé ni écrit sur disque. Ce qui les précède est
            // décompressé pour être sauté : on le borne aussi, contre une archive piégée qui occuperait le téléphone.
            var entries = 0
            var skipped = 0
            while (photo == null || json == null) {
                val e = zip.nextEntry ?: break
                if (++entries > MAX_ENTRIES) throw Invalid(NOT_A_BLOC)
                when {
                    e.name == "photo.jpg" && photo == null -> photo = capped(zip, MAX_PHOTO)
                    e.name == "bloc.json" && json == null -> json = capped(zip, MAX_JSON)
                    else -> skipped += capped(zip, MAX_SKIPPED - skipped).size
                }
            }
        } catch (e: Invalid) {
            throw e
        } catch (e: Exception) {
            throw Invalid(NOT_A_BLOC)
        }
        if (photo == null || json == null) throw Invalid(NOT_A_BLOC)
        val root = try {
            Json(String(json, Charsets.UTF_8)).parse() as? Map<*, *>
        } catch (e: Exception) {
            null
        } ?: throw Invalid(NOT_A_BLOC)

        val format = (root["format"] as? Double) ?: throw Invalid(NOT_A_BLOC)
        if (format > FORMAT) throw Invalid("Ce bloc vient d'une version plus récente de Flashboard : mettez l'application à jour")
        if (format < 1 || format != Math.floor(format)) throw Invalid(NOT_A_BLOC)
        val w = dimension(root["width"])
        val h = dimension(root["height"])
        val list = root["holds"] as? List<*> ?: throw Invalid(NOT_A_BLOC)
        if (list.size > MAX_HOLDS) throw Invalid(NOT_A_BLOC)
        val holds = list.map { item ->
            val m = item as? Map<*, *> ?: throw Invalid(NOT_A_BLOC)
            val role = Role.values().firstOrNull { it.name == m["role"] } ?: throw Invalid(NOT_A_BLOC)
            val raw = m["points"] as? List<*> ?: throw Invalid(NOT_A_BLOC)
            if (raw.size % 2 != 0 || raw.size < 6 || raw.size > MAX_POINTS) throw Invalid(NOT_A_BLOC)
            val pts = FloatArray(raw.size) {
                val v = (raw[it] as? Double)?.takeIf { d -> d.isFinite() } ?: throw Invalid(NOT_A_BLOC)
                v.toFloat().coerceIn(0f, (if (it % 2 == 0) w else h).toFloat())
            }
            Entry(role, pts)
        }
        return Content(photo, w, h, holds, meta(root), stickers(root), stickerStyle(root))
    }

    /** Champs facultatifs : une valeur absente, inconnue ou mal formée est ignorée, elle ne rend pas le fichier invalide. */
    private fun meta(root: Map<*, *>): BlocMeta {
        val grade = (root["grade"] as? Map<*, *>)?.let { g ->
            val system = GradeSystem.values().firstOrNull { it.name == g["system"] }
            val value = g["value"] as? String
            val normal = value?.let { system?.normalize(it) }
            if (system != null && normal != null) Grade(system, normal) else null
        }
        // Deux règles qui s'excluent : la première écrite est gardée.
        var rules = BlocMeta()
        for (r in (root["rules"] as? List<*>).orEmpty()) {
            val rule = Rule.values().firstOrNull { it.name == r } ?: continue
            if (rule.excludes !in rules.rules) rules = rules.withRule(rule)
        }
        return BlocMeta(
            (root["name"] as? String).orEmpty().trim().take(BlocMeta.MAX_NAME), grade, rules.rules,
            (root["note"] as? String).orEmpty().trim().take(BlocMeta.MAX_NOTE),
        )
    }

    private fun stickerStyle(root: Map<*, *>): Int {
        val v = root["stickerStyle"] as? Double ?: return 0
        return (1 until Sticker.STYLE_COUNT).firstOrNull { it.toDouble() == v } ?: 0
    }

    private fun sticker(s: Sticker): String {
        val kind = when (val k = s.kind) {
            StickerKind.Name -> "name"
            StickerKind.Grade -> "grade"
            StickerKind.Note -> "note"
            is StickerKind.OfRule -> "rule\",\"rule\":\"${k.rule.name}"
        }
        return String.format(
            Locale.ROOT, "{\"kind\":\"%s\",\"x\":%.4f,\"y\":%.4f,\"scale\":%.3f,\"rotation\":%.1f%s}",
            kind, s.x, s.y, s.scale, s.rotation, if (s.compact) ",\"compact\":true" else "",
        )
    }

    /** Autocollants facultatifs : une entrée inconnue ou mal formée est ignorée, les valeurs hors bornes sont ramenées dedans, un seul autocollant par information. */
    private fun stickers(root: Map<*, *>): List<Sticker> {
        val out = ArrayList<Sticker>()
        for (item in (root["stickers"] as? List<*>).orEmpty()) {
            if (out.size >= Sticker.MAX_COUNT) break
            val m = item as? Map<*, *> ?: continue
            val kind = when (m["kind"]) {
                "name" -> StickerKind.Name
                "grade" -> StickerKind.Grade
                "note" -> StickerKind.Note
                "rule" -> StickerKind.OfRule(Rule.values().firstOrNull { it.name == m["rule"] } ?: continue)
                else -> continue
            }
            if (out.any { it.kind == kind }) continue
            fun num(key: String, default: Float? = null) = (m[key] as? Double)?.takeIf { it.isFinite() }?.toFloat() ?: default
            val x = num("x") ?: continue
            val y = num("y") ?: continue
            out.add(Sticker(
                kind, x.coerceIn(0f, 1f), y.coerceIn(0f, 1f),
                (num("scale") ?: 1f).coerceIn(Sticker.MIN_SCALE, Sticker.MAX_SCALE), Sticker.turn(num("rotation") ?: 0f),
                kind is StickerKind.OfRule,   // une règle est toujours une icône seule
            ))
        }
        return out
    }

    private fun quote(text: String): String {
        val b = StringBuilder("\"")
        for (c in text) when {
            c == '"' -> b.append("\\\"")
            c == '\\' -> b.append("\\\\")
            c == '\n' -> b.append("\\n")
            c == '\r' -> b.append("\\r")
            c == '\t' -> b.append("\\t")
            c < ' ' -> b.append(String.format(Locale.ROOT, "\\u%04x", c.code))
            else -> b.append(c)
        }
        return b.append('"').toString()
    }

    private const val NOT_A_BLOC = "Ce fichier n'est pas un bloc Flashboard"

    private fun dimension(v: Any?): Int {
        val d = v as? Double ?: throw Invalid(NOT_A_BLOC)
        if (d < 1 || d != Math.floor(d)) throw Invalid(NOT_A_BLOC)
        if (d > MAX_FILE_SIDE) throw Invalid("Ce bloc contient une photo trop grande")
        if (d < MIN_SIDE) throw Invalid(NOT_A_BLOC)
        return d.toInt()
    }

    /** Les points d'une prise ramenés à une photo réduite du facteur `f`. */
    fun scaled(points: FloatArray, f: Float) = if (f == 1f) points else FloatArray(points.size) { points[it] * f }

    private fun capped(s: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = s.read(buf)
            if (n < 0) break
            if (out.size() + n > max) throw Invalid(NOT_A_BLOC)
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** Lecteur JSON minimal : objets, tableaux, chaînes, nombres (Double), booléens, null. */
    private class Json(val s: String) {
        var i = 0

        fun parse(): Any? {
            val v = value(0)
            ws()
            if (i != s.length) fail()
            return v
        }

        fun fail(): Nothing = throw IllegalArgumentException("JSON invalide")

        fun ws() {
            while (i < s.length && s[i] in " \t\r\n") i++
        }

        fun value(depth: Int): Any? {
            if (depth > 16) fail()
            ws()
            if (i >= s.length) fail()
            return when (s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> string()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> number()
            }
        }

        fun obj(depth: Int): Map<String, Any?> {
            expect('{')
            val m = HashMap<String, Any?>()
            ws()
            if (peek('}')) return m
            while (true) {
                ws()
                val k = string()
                ws()
                expect(':')
                m[k] = value(depth + 1)
                ws()
                if (peek('}')) return m
                expect(',')
            }
        }

        fun arr(depth: Int): List<Any?> {
            expect('[')
            val l = ArrayList<Any?>()
            ws()
            if (peek(']')) return l
            while (true) {
                l.add(value(depth + 1))
                ws()
                if (peek(']')) return l
                expect(',')
            }
        }

        fun peek(c: Char): Boolean {
            if (i < s.length && s[i] == c) {
                i++
                return true
            }
            return false
        }

        fun expect(c: Char) {
            if (!peek(c)) fail()
        }

        fun literal(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) fail()
            i += word.length
            return v
        }

        fun number(): Double {
            val start = i
            while (i < s.length && s[i] in "+-0123456789.eE") i++
            if (start == i) fail()
            return s.substring(start, i).toDouble()
        }

        fun string(): String {
            expect('"')
            val b = StringBuilder()
            while (true) {
                if (i >= s.length) fail()
                val c = s[i++]
                when {
                    c == '"' -> return b.toString()
                    c == '\\' -> {
                        if (i >= s.length) fail()
                        when (val e = s[i++]) {
                            '"', '\\', '/' -> b.append(e)
                            'b' -> b.append('\b')
                            'f' -> b.append('\u000c')
                            'n' -> b.append('\n')
                            'r' -> b.append('\r')
                            't' -> b.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) fail()
                                b.append(s.substring(i, i + 4).toInt(16).toChar())
                                i += 4
                            }
                            else -> fail()
                        }
                    }
                    else -> b.append(c)
                }
            }
        }
    }
}
