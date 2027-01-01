package atelier.fabrication

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal fun type(ref: JsonObject): String = when (ref.txt("kind")) {
    "model" -> nom(ref.txt("model_id"))

    "array" -> "List<${type(ref.obj("items"))}${if ("items_nullable" in ref) "?" else ""}>"

    else -> when (val nom = ref.txt("name")) {
        "string", "uuid" -> "String"
        "integer" -> "Int"
        "number" -> "Double"
        "boolean" -> "Boolean"
        "date" -> "LocalDate"
        "datetime" -> "Instant"
        "json" -> "ValeurJson"
        "null" -> "Nothing"
        "binary" -> "PieceJointe"
        else -> error("type inconnu : $nom")
    }
}

internal fun JsonObject.contientFichier(): Boolean = when (txt("kind")) {
    "primitive" -> txt("name") == "binary"
    "array" -> obj("items").contientFichier()
    else -> false
}

internal fun JsonObject.contientFichierDirect() = when (txt("kind")) {
    "object" -> champs().any { it.obj("type").contientFichier() }
    "array" -> obj("items").contientFichier()
    else -> obj("type").contientFichier()
}

internal fun JsonObject.binaireSimple() = champs().singleOrNull()?.let {
    it.bool("required") && !it.bool("nullable") && it.obj("type").option("name") == "binary"
} == true

internal fun JsonObject.tableau() = JsonObject(
    mapOf("kind" to JsonPrimitive("array"), "items" to obj("items")) +
        filterKeys { it == "items_nullable" }
)

internal fun Contrat.serialiseur(ref: JsonObject, ecrire: Boolean = false): String =
    when (ref.txt("kind")) {
        "model" -> serialiseurModele(modeles.getValue(ref.txt("model_id")), ecrire)

        "array" -> "ListSerializer(${serialiseur(
            ref.obj("items"),
            ecrire
        )}${if ("items_nullable" in ref) ".nullable" else ""})"

        else -> when (val t = type(ref)) {
            "Int", "Double", "Boolean" -> if (ecrire) "$t.serializer()" else "${t}Json"
            else -> "$t.serializer()"
        }
    }

internal fun Contrat.serialiseurModele(modele: JsonObject, ecrire: Boolean = false): String =
    when (modele.txt("kind")) {
        "array" -> serialiseur(modele.tableau(), ecrire)

        "scalar" -> serialiseur(modele.obj("type"), ecrire)

        else -> (modele["additional_properties"] as? JsonObject)?.let {
            "MapSerializer(String.serializer(), ${serialiseur(it, ecrire)})"
        } ?: (if (ecrire) "$paquet." else "") + "${nom(modele.txt("id"))}.serializer()"
    }

internal fun Contrat.modele(modele: JsonObject): String {
    val n = nom(modele.txt("id"))
    val preuves = modele.liste("evidence").map { it.txt("locator") }
    accepte(preuves.none { it.contains("/anyOf/") || it.contains("/allOf/") }) {
        "composition non prise en charge"
    }
    if (modele.txt("kind") != "object") {
        val ref = if (modele.txt("kind") == "array") modele.tableau() else modele.obj("type")
        return "typealias $n = ${type(ref)}"
    }
    val champs = modele.champs()
    (modele["additional_properties"] as? JsonObject)?.let {
        accepte(champs.isEmpty()) { "dictionnaire avec champs fixes" }
        return "typealias $n = Map<String, ${type(it)}>"
    }
    val union = preuves.filter { it.contains("/oneOf/") }
    if (union.isNotEmpty()) return union(n, modele, preuves)
    val noms = champs.map { it.txt("name") }.groupBy(::membre).values.filter { it.size > 1 }
    require(noms.isEmpty()) { "collision des champs : $noms" }
    val json = !modele.contientFichierDirect()
    val annotation = if (json) "@Serializable\n" else ""
    if (champs.isEmpty()) return "${annotation}data object $n"
    val declarations = champs.joinToString(",\n    ") { champ ->
        val nom = champ.txt("name")
        val t = type(champ.obj("type"))
        val obligatoire = champ.bool("required")
        val nullable = champ.bool("nullable")
        val attributs = buildList {
            if (json && nom.contains('.')) add("@SerialName(${q(nom)})")
            if (json && !obligatoire && !nullable) {
                val serie = serialiseur(champ.obj("type"))
                val classe = "SerieOptionnelle${optionnelles.keys.indexOf(serie).takeIf {
                    it >= 0
                } ?: optionnelles.size}"
                optionnelles.putIfAbsent(
                    serie,
                    "internal object $classe : Optionnelle<$t>({ $serie })"
                )
                add("@Serializable(with = $classe::class)")
            }
        }
        val declaration = when {
            obligatoire -> t + if (nullable) "?" else ""
            nullable -> "Champ<$t> = Champ.Absent"
            else -> "$t? = null"
        }
        (attributs + "val ${membre(nom)}: $declaration").joinToString(" ")
    }
    return "${annotation}data class $n(\n    $declarations,\n) {\n    override fun toString() = ${q(
        n
    )}\n}"
}

private fun Contrat.union(n: String, modele: JsonObject, preuves: List<String>): String {
    val champs = modele.champs()
    accepte(
        preuves.count { it.contains("/oneOf/") } == 2 && champs.size == 2 &&
            champs.none { it.bool("required") || it.bool("nullable") }
    ) {
        "union : deux branches à une clé obligatoire distincte sont prises en charge"
    }
    val branches = champs.associate { champ ->
        val branche = modeles.values.singleOrNull { candidate ->
            val champBranche = if (candidate.txt("kind") ==
                "object"
            ) {
                candidate.champs().singleOrNull()
            } else {
                null
            }
            candidate != modele && champBranche != null && champBranche.bool("required") &&
                !champBranche.bool("nullable") && champBranche.txt("name") == champ.txt("name") &&
                champBranche.obj("type") == champ.obj("type") &&
                candidate.liste("evidence").any { it.txt("locator") in preuves }
        } ?: throw NonPrisEnCharge("branche d’union non décrite")
        champ.txt("name") to branche
    }
    val fermetures = branches.values.map {
        it["additional_properties"] == JsonPrimitive(false)
    }.distinct()
    accepte(fermetures.size == 1) { "union : fermeture différente entre les branches" }
    val fermee = fermetures.single() || modele["additional_properties"] == JsonPrimitive(false)
    val noms = branches.mapValues { utiliser(it.value.txt("id")) }
    val variantes = noms.values.joinToString("\n    ") { "data class En$it(val valeur: $it) : $n" }
    val choix = noms.entries.joinToString(",\n    ") { (cle, b) ->
        "branche(${q(cle)}, $b.serializer(), $n::En$b) { (it as? $n.En$b)?.valeur }"
    }
    return """
        |@Serializable(with = Serie$n::class)
        |sealed interface $n {
        |    $variantes
        |}
        |internal object Serie$n : Union<$n>(${q(n)}, $fermee,
        |    $choix,
        |)
    """.trimMargin()
}
