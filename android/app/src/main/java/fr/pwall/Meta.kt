package fr.pwall

/** Couleurs de niveau des salles (celles d'Arkose), de la plus facile à la plus dure. */
val GRADE_COLORS = listOf("jaune", "vert", "bleu", "rouge", "noir", "violet")

/** Un système de cotation et ses valeurs, de la plus facile à la plus dure. */
enum class GradeSystem(val label: String, val values: List<String>) {
    /** Couleur de la salle, avec un niveau de 1 à 5 facultatif : « bleu » ou « bleu-3 ». */
    COLOR("Arkose", GRADE_COLORS.flatMap { c -> listOf(c) + (1..5).map { "$c-$it" } }),
    /** Écrite en majuscules, comme dans les topos de bloc ; un fichier plus ancien la donne en minuscules. */
    FONT("Fontainebleau", listOf("3", "4", "4+", "5", "5+", "6A", "6A+", "6B", "6B+", "6C", "6C+", "7A", "7A+", "7B", "7B+", "7C", "7C+", "8A", "8A+", "8B", "8B+", "8C", "8C+", "9A")),
    V("V", (0..17).map { "V$it" });

    /** La valeur telle que le système l'écrit, ou null si elle n'en fait pas partie. */
    fun normalize(raw: String): String? {
        val v = if (this == COLOR) raw.trim().lowercase() else raw.trim().uppercase()
        return v.takeIf { it in values }
    }
}

class Grade(val system: GradeSystem, val value: String) {
    /** La couleur d'une cotation Arkose (« bleu »), null pour les autres systèmes. */
    val color get() = if (system == GradeSystem.COLOR) value.substringBefore('-') else null
    /** Le niveau de 1 à 5 d'une cotation Arkose, s'il est précisé. */
    val level get() = if (system == GradeSystem.COLOR) value.substringAfter('-', "").toIntOrNull() else null
    /** Ce qu'on lit sur l'autocollant : « Bleu 3 », « 6B+ », « V4 ». */
    val display get() = color?.let { c -> c.replaceFirstChar { it.uppercase() } + (level?.let { " $it" } ?: "") } ?: value

    override fun equals(other: Any?) = other is Grade && other.system == system && other.value == value
    override fun hashCode() = 31 * system.hashCode() + value.hashCode()
}

/** Une règle du bloc, à cocher. */
enum class Rule(val label: String) {
    FEET_OPEN("Pieds libres"),
    NO_FOOT("No foot"),
    NO_MATCH("No match"),
    SIT_START("Départ assis"),
    LOOP("Boucle"),
    UP_DOWN("Aller-retour"),
    NO_ARETE("Sans arête");

    /** La règle qui ne se pose pas avec celle-ci : pieds libres et sans pied s'excluent. */
    val excludes get() = when (this) {
        FEET_OPEN -> NO_FOOT
        NO_FOOT -> FEET_OPEN
        else -> null
    }
}

/** Ce qu'on sait d'un bloc en plus de ses prises ; tout est facultatif. */
class BlocMeta(val name: String = "", val grade: Grade? = null, val rules: Set<Rule> = emptySet(), val note: String = "") {
    val isEmpty get() = name.isEmpty() && grade == null && rules.isEmpty() && note.isEmpty()

    /** Les règles avec `rule` en plus, sans celle qu'elle exclut. */
    fun withRule(rule: Rule) = BlocMeta(name, grade, rules - listOfNotNull(rule.excludes).toSet() + rule, note)

    fun withoutRule(rule: Rule) = BlocMeta(name, grade, rules - rule, note)

    fun copy(name: String = this.name, grade: Grade? = this.grade, note: String = this.note) = BlocMeta(name, grade, rules, note)

    companion object {
        const val MAX_NAME = 60
        const val MAX_NOTE = 200
    }
}

/** Ce qu'un autocollant montre : le nom, la cotation, une règle ou le texte libre. */
sealed class StickerKind {
    object Name : StickerKind()
    object Grade : StickerKind()
    object Note : StickerKind()
    data class OfRule(val rule: Rule) : StickerKind()
}

/** Un coin de la photo, où les autocollants se rangent. */
enum class Corner(val right: Boolean, val bottom: Boolean) {
    TOP_LEFT(false, false), TOP_RIGHT(true, false), BOTTOM_LEFT(false, true), BOTTOM_RIGHT(true, true),
}

/** Le rangement d'un autocollant : son coin et, pour une règle, sa place dans la rangée en partant du coin. */
data class Dock(val corner: Corner, val rank: Float = 0f)

/**
 * Où et comment une information du bloc est montrée sur la photo ; la valeur vient de `BlocMeta`.
 * `x` et `y` : le centre, en fraction de la photo (0 à 1) ; `scale` : 1 est la taille de référence ;
 * `rotation` : en degrés ; `compact` : une règle réduite à son icône.
 * `dock` n'est pas enregistré : il se relit sur les positions à l'ouverture (`StickerLayout.deduce`).
 */
data class Sticker(
    val kind: StickerKind, val x: Float, val y: Float,
    val scale: Float = 1f, val rotation: Float = 0f, val compact: Boolean = false,
    val dock: Dock? = null,
) {
    companion object {
        const val MIN_SCALE = 0.6f
        const val MAX_SCALE = 2.4f
        const val MAX_COUNT = 16
        const val STYLE_COUNT = 3   // styles d'autocollant, les mêmes pour tout le bloc

        /** Ramène une rotation dans ]-180, 180]. */
        fun turn(degrees: Float): Float {
            val r = ((degrees + 180f) % 360f + 360f) % 360f - 180f
            return if (r == -180f) 180f else r
        }
    }
}
