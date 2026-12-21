package fr.pwall

/** Couleurs de niveau des salles, de la plus facile à la plus dure. */
val GRADE_COLORS = listOf("jaune", "vert", "bleu", "rouge", "noir", "violet")

/** Un système de cotation et ses valeurs, de la plus facile à la plus dure. */
enum class GradeSystem(val label: String, val values: List<String>) {
    /** Couleur de la salle, précisée par un niveau de 1 à 5 : « bleu-3 ». */
    COLOR("Couleur", GRADE_COLORS.flatMap { c -> (1..5).map { "$c-$it" } }),
    FONT("Fontainebleau", listOf("3", "4", "4+", "5", "5+", "6a", "6a+", "6b", "6b+", "6c", "6c+", "7a", "7a+", "7b", "7b+", "7c", "7c+", "8a", "8a+", "8b", "8b+", "8c", "8c+", "9a")),
    V("V", (0..17).map { "V$it" }),
}

class Grade(val system: GradeSystem, val value: String) {
    override fun equals(other: Any?) = other is Grade && other.system == system && other.value == value
    override fun hashCode() = 31 * system.hashCode() + value.hashCode()
}

/** Une règle du bloc, à cocher. */
enum class Rule(val label: String) {
    NO_FOOT("Sans pied"),
    NO_MATCH("Sans ramener"),
    LOOP("Boucle"),
}

/** Ce qu'on sait d'un bloc en plus de ses prises ; tout est facultatif. */
class BlocMeta(val name: String = "", val grade: Grade? = null, val rules: Set<Rule> = emptySet(), val note: String = "") {
    val isEmpty get() = name.isEmpty() && grade == null && rules.isEmpty() && note.isEmpty()

    companion object {
        const val MAX_NAME = 60
        const val MAX_NOTE = 200
    }
}
