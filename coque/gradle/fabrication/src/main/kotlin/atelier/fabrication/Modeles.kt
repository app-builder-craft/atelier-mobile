package atelier.fabrication

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal fun Contrat.type(ref: JsonObject): String = when (ref.txt("kind")) {
    "model" -> {
        ref.cles("kind", "model_id")
        val modele = modeles.getValue(ref.txt("model_id"))
        require(!modele.binaire()) { "un fichier est réservé au multipart" }
        nom(modele.txt("id"))
    }

    "array" -> {
        ref.cles("kind", "items", "items_nullable")
        val nullable = "items_nullable" in ref
        require(!nullable || ref.bool("items_nullable")) {
            "items_nullable doit valoir true ou être absent"
        }
        "List<${type(ref.obj("items"))}${if (nullable) "?" else ""}>"
    }

    "primitive" -> {
        ref.cles("kind", "name")
        when (val nom = ref.txt("name")) {
            "string", "uuid" -> "String"
            "integer" -> "Int"
            "number" -> "Double"
            "boolean" -> "Boolean"
            "date" -> "LocalDate"
            "datetime" -> "Instant"
            else -> error("type $nom non pris en charge")
        }
    }

    else -> error("type non pris en charge : $ref")
}

internal fun JsonObject.binaire() = this["kind"] == JsonPrimitive("object") &&
    champs().singleOrNull()?.obj("type") ==
    JsonObject(mapOf("kind" to JsonPrimitive("primitive"), "name" to JsonPrimitive("binary")))

internal fun Contrat.lire(ref: JsonObject, valeur: String): String = when (val t = type(ref)) {
    "String" ->
        "texte($valeur)" +
            if (ref.txt("name") == "uuid") ".also { verifierUuid(it) }" else ""

    "Int" -> "entier($valeur)"

    "Double" -> "nombre($valeur)"

    "Boolean" -> "booleen($valeur)"

    "LocalDate", "Instant" -> "$t.parse(texte($valeur))"

    else -> when (ref.txt("kind")) {
        "array" -> "$valeur.jsonArray.map { ${lire(
            ref.obj("items"),
            if ("items_nullable" in ref) "element" else "it"
        ).let {
            if ("items_nullable" in ref) "nullable(it) { element -> $it }" else it
        }} }"

        else -> "lire$t($valeur)"
    }
}

internal fun Contrat.ecrire(ref: JsonObject, valeur: String): String = when (val t = type(ref)) {
    "String" -> if (ref.txt("name") ==
        "uuid"
    ) {
        "JsonPrimitive($valeur.also { verifierUuid(it) })"
    } else {
        "JsonPrimitive($valeur)"
    }

    "Int", "Boolean" -> "JsonPrimitive($valeur)"

    "Double" -> "JsonPrimitive($valeur.also { require(it.isFinite()) })"

    "LocalDate", "Instant" -> "JsonPrimitive($valeur.toString())"

    else -> when (ref.txt("kind")) {
        "array" -> "JsonArray($valeur.map { ${ecrire(
            ref.obj("items"),
            if ("items_nullable" in ref) "element" else "it"
        ).let {
            if ("items_nullable" in ref) "it?.let { element -> $it } ?: JsonNull" else it
        }} })"

        else -> "ecrire$t($valeur)"
    }
}

internal fun contraintes(doc: JsonObject, valeur: String): String {
    val contraintes = doc["constraints"]?.let { doc.obj("constraints") } ?: return valeur
    val controles = contraintes.map { (cle, limite) ->
        val source = when (cle) {
            "min_length", "max_length" ->
                "texte(it).count { caractere -> !caractere.isLowSurrogate() }"

            "min_items", "max_items" -> "it.jsonArray.size"

            "minimum", "maximum" -> "nombre(it)"

            else -> error("contrainte $cle non prise en charge")
        }
        val borne =
            limite.toString().toDoubleOrNull()?.takeIf(Double::isFinite)
                ?: error("borne invalide : $cle")
        val signe = if (cle.startsWith("min")) ">=" else "<="
        "require($source $signe $borne)"
    }
    return if (controles.isEmpty()) {
        valeur
    } else {
        "$valeur.also { if (it != JsonNull) { ${controles.joinToString(
            "; "
        )} } }"
    }
}

internal fun Contrat.modele(modele: JsonObject): String {
    val id = modele.txt("id")
    val n = nom(id)
    val visibilite = if (session?.modele == id) "private " else ""
    modele.cles(
        "id", "kind", "status", "description", "evidence", "fields", "items", "type",
        "additional_properties"
    )
    if (modele.binaire()) {
        require(
            operations.values.any { op ->
                op.obj("request")["body"]?.let { op.obj("request").obj("body") }?.let {
                    it.txt("model_id") == id &&
                        it.textes("media_types") == listOf("multipart/form-data")
                } == true
            }
        ) { "modèle binaire employé hors multipart" }
        return ""
    }
    val composition = modele.liste("evidence").map { it.txt("locator") }
    val union = composition.filter { it.contains("/oneOf/") }
    require(
        composition.none {
            it.contains("/anyOf/") || it.contains("/allOf/")
        }
    ) { "composition non prise en charge" }
    val fermee = modele["additional_properties"] == JsonPrimitive(false)
    require("additional_properties" !in modele || fermee) { "dictionnaire non pris en charge" }
    if (modele.txt("kind") != "object") {
        require(union.isEmpty() && !fermee)
        val alias = when (modele.txt("kind")) {
            "array" -> JsonObject(
                mapOf(
                    "kind" to JsonPrimitive("array"),
                    "items" to modele.obj("items")
                )
            )

            "scalar" -> modele.obj("type").also { require(it.txt("kind") == "primitive") }

            else -> error("forme non prise en charge")
        }
        return "${visibilite}typealias $n = ${type(alias)}\n" +
            "private fun lire$n(brut: JsonElement): $n = ${lire(alias, "brut")}\n" +
            "private fun ecrire$n(valeur: $n): JsonElement = ${ecrire(alias, "valeur")}"
    }
    val champs = modele.champs()
    val noms = champs.map { it.txt("name") }
    require(noms.distinct().size == noms.size && noms.none { it.matches(Regex("component[0-9]+")) })
    val fermeture = if (fermee) {
        "require(objet.keys.all { it in setOf(${noms.joinToString(
            ", ",
            transform = ::q
        )}) })"
    } else {
        ""
    }
    if (union.isNotEmpty()) {
        require(
            union.size == 2 && champs.size == 2 &&
                champs.all { !it.bool("required") && !it.bool("nullable") }
        ) {
            "union : deux branches à une clé obligatoire distincte sont prises en charge"
        }
        val branches = champs.associateWith { champ ->
            modeles.values.single { branche ->
                branche != modele && branche.txt("kind") == "object" &&
                    branche.champs().singleOrNull() ==
                    JsonObject(champ + ("required" to JsonPrimitive(true))) &&
                    branche.liste("evidence").any { it.txt("locator") in composition }
            }
        }
        val fermetures = branches.values.map {
            it["additional_properties"] == JsonPrimitive(false)
        }.distinct()
        require(fermetures.size == 1) { "union : fermeture différente entre les branches" }
        val controleBranche = if (fermetures.single()) "require(objet.size == 1)" else ""
        val nomsBranches = branches.mapValues { nom(it.value.txt("id")) }
        return """
            |${visibilite}sealed interface $n {
            |    ${nomsBranches.values.joinToString("\n    ") {
            "data class En$it(val valeur: $it) : $n"
        }}
            |}
            |private fun lire$n(brut: JsonElement): $n {
            |    val objet = brut.jsonObject
            |    $fermeture
            |    $controleBranche
            |    require(listOf(${noms.joinToString(
            ", ",
            transform = ::q
        )}).count { it in objet } == 1)
            |    return when {
            |        ${nomsBranches.entries.joinToString("\n        ") { (champ, branche) ->
            val cle = q(champ.txt("name"))
            "$cle in objet -> $n.En$branche(lire$branche(JsonObject(mapOf($cle to objet.getValue($cle)))))"
        }}
            |        else -> error("branche absente")
            |    }
            |}
            |private fun ecrire$n(valeur: $n): JsonElement = when (val branche = valeur) {
            |    ${nomsBranches.values.joinToString("\n    ") {
            "is $n.En$it -> ecrire$it(branche.valeur)"
        }}
            |}
        """.trimMargin()
    }
    if (champs.isEmpty()) {
        return "${visibilite}data object $n\n" +
            "private fun lire$n(brut: JsonElement): $n " +
            "{ val objet = brut.jsonObject; $fermeture; return $n }\n" +
            "private fun ecrire$n(valeur: $n): JsonElement = JsonObject(emptyMap())"
    }
    val declarations = champs.map { champ ->
        champ.cles(
            "name", "description", "required", "nullable", "type", "evidence", "allowed_values",
            "constraints", "format"
        )
        require("format" !in champ) { "format non pris en charge : ${champ.txt("name")}" }
        require("allowed_values" !in champ || type(champ.obj("type")) == "String") {
            "valeurs énumérées non textuelles"
        }
        val t = type(champ.obj("type"))
        val declaration = when {
            champ.bool("required") -> t + if (champ.bool("nullable")) "?" else ""
            champ.bool("nullable") -> "Champ<$t> = Champ.Absent"
            else -> "$t? = null"
        }
        "val ${membre(champ.txt("name"))}: $declaration"
    }
    val lecture = champs.joinToString(",\n        ") { champ ->
        val cle = q(champ.txt("name"))
        val obligatoire = champ.bool("required")
        val nul = champ.bool("nullable")
        val lu = lire(champ.obj("type"), contraintes(champ, "element"))
        when {
            obligatoire && nul -> "nullable(objet.getValue($cle)) { element -> $lu }"

            obligatoire -> "objet.getValue($cle).let { element -> $lu }"

            nul ->
                "objet[$cle]?.let { Champ.Present(nullable(it) { element -> $lu }) } ?: Champ.Absent"

            else -> "objet[$cle]?.let { element -> $lu }"
        }
    }
    val ecriture = champs.joinToString("\n    ") { champ ->
        val cle = q(champ.txt("name"))
        val valeur = "valeur.${membre(champ.txt("name"))}"
        val obligatoire = champ.bool("required")
        val nul = champ.bool("nullable")
        val encode = contraintes(champ, ecrire(champ.obj("type"), "element"))
        when {
            obligatoire && nul -> "put($cle, $valeur?.let { element -> $encode } ?: JsonNull)"

            obligatoire -> "put($cle, $valeur.let { element -> $encode })"

            nul ->
                "($valeur as? Champ.Present)?.let { " +
                    "put($cle, it.valeur?.let { element -> $encode } ?: JsonNull) }"

            else -> "$valeur?.let { element -> put($cle, $encode) }"
        }
    }
    return """
        |${visibilite}data class $n(
        |    ${declarations.joinToString(",\n    ")},
        |) {
        |    override fun toString() = "$n"
        |}
        |private fun lire$n(brut: JsonElement): $n {
        |    val objet = brut.jsonObject
        |    $fermeture
        |    return $n(
        |        $lecture,
        |    )
        |}
        |private fun ecrire$n(valeur: $n): JsonElement = buildJsonObject {
        |    $ecriture
        |}
    """.trimMargin()
}
