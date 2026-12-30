package atelier.fabrication

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal fun Contrat.type(ref: JsonObject): String = when (ref.txt("kind")) {
    "model" -> {
        ref.cles("kind", "model_id")
        val modele = modeles.getValue(ref.txt("model_id"))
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
            "json" -> "ValeurJson"
            "null" -> "Nothing"
            "binary" -> "Fichier"
            else -> error("type $nom inconnu")
        }
    }

    else -> error("type non pris en charge : $ref")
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

internal fun JsonObject.binaireHistorique() = champs().singleOrNull()?.let {
    it.bool("required") && !it.bool("nullable") && it.obj("type").txt("kind") == "primitive" &&
        it.obj("type").txt("name") == "binary" && "constraints" !in it
} == true

internal fun Contrat.lire(ref: JsonObject, valeur: String): String = when (val t = type(ref)) {
    "String" ->
        "texte($valeur)" +
            if (ref.txt("name") == "uuid") ".also { verifierUuid(it) }" else ""

    "Int" -> "entier($valeur)"

    "Double" -> "nombre($valeur)"

    "Boolean" -> "booleen($valeur)"

    "ValeurJson" -> "ValeurJson(($valeur).also { require(it != JsonNull) })"

    "Nothing" -> "nul($valeur)"

    "Fichier" -> "error(\"fichier dans JSON\")"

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

    "ValeurJson" -> "$valeur.brut.also { require(it != JsonNull) }"

    "Nothing" -> "JsonNull"

    "Fichier" -> "error(\"fichier dans JSON\")"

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
    val contraintes = (doc["constraints"] as? JsonObject).orEmpty()
    val controles = contraintes.map { (cle, limite) ->
        if (cle ==
            "pattern"
        ) {
            return@map "require(Regex(${q(
                doc.obj("constraints").txt(cle)
            )}).containsMatchIn(texte(it)))"
        }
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
    } + if (doc.option("format") == "email") listOf("verifierCourriel(texte(it))") else emptyList()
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
    val visibilite = ""
    modele.cles(
        "id", "kind", "status", "description", "evidence", "fields", "items", "type",
        "additional_properties"
    )
    val composition = modele.liste("evidence").map { it.txt("locator") }
    val union = composition.filter { it.contains("/oneOf/") }
    accepte(
        composition.none {
            it.contains("/anyOf/") || it.contains("/allOf/")
        }
    ) { "composition non prise en charge" }
    val fermee = modele["additional_properties"] == JsonPrimitive(false)
    val supplement = modele["additional_properties"] as? JsonObject
    if (supplement != null) {
        accepte(modele.txt("kind") == "object" && modele.champs().isEmpty()) {
            "dictionnaire avec champs fixes"
        }
        val t = type(supplement)
        val lu = lire(supplement, "valeur")
        val encode = ecrire(supplement, "element")
        return """
            |typealias $n = Map<String, $t>
            |internal fun lire$n(brut: JsonElement): $n =
            |    brut.jsonObject.mapValues { (_, valeur) -> $lu }
            |internal fun ecrire$n(valeur: $n): JsonElement =
            |    JsonObject(valeur.mapValues { (_, element) -> $encode })
        """.trimMargin()
    }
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
            "internal fun lire$n(brut: JsonElement): $n = ${lire(alias, "brut")}\n" +
            "internal fun ecrire$n(valeur: $n): JsonElement = ${ecrire(alias, "valeur")}"
    }
    val champs = modele.champs()
    val noms = champs.map { it.txt("name") }
    val collisions = noms.groupBy(::membre).values.filter { it.size > 1 }
    require(collisions.isEmpty()) { "collision des champs : $collisions" }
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
        accepte(
            union.size == 2 && champs.size == 2 &&
                champs.all { !it.bool("required") && !it.bool("nullable") }
        ) {
            "union : deux branches à une clé obligatoire distincte sont prises en charge"
        }
        val branches = champs.associateWith { champ ->
            modeles.values.singleOrNull { branche ->
                branche != modele && branche.txt("kind") == "object" &&
                    branche.champs().singleOrNull() ==
                    JsonObject(champ + ("required" to JsonPrimitive(true))) &&
                    branche.liste("evidence").any { it.txt("locator") in composition }
            } ?: throw NonPrisEnCharge("branche d’union non décrite")
        }
        val fermetures = branches.values.map {
            it["additional_properties"] == JsonPrimitive(false)
        }.distinct()
        accepte(fermetures.size == 1) { "union : fermeture différente entre les branches" }
        val controleBranche = if (fermetures.single()) "require(objet.size == 1)" else ""
        val nomsBranches = branches.mapValues { nom(it.value.txt("id")) }
        branches.values.forEach { utiliser(it.txt("id")) }
        return """
            |${visibilite}sealed interface $n {
            |    ${nomsBranches.values.joinToString("\n    ") {
            "data class En$it(val valeur: $it) : $n"
        }}
            |}
            |internal fun lire$n(brut: JsonElement): $n {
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
            |internal fun ecrire$n(valeur: $n): JsonElement = when (val branche = valeur) {
            |    ${nomsBranches.values.joinToString("\n    ") {
            "is $n.En$it -> ecrire$it(branche.valeur)"
        }}
            |}
        """.trimMargin()
    }
    if (champs.isEmpty()) {
        return "${visibilite}data object $n\n" +
            "internal fun lire$n(brut: JsonElement): $n " +
            "{ val objet = brut.jsonObject; $fermeture; return $n }\n" +
            "internal fun ecrire$n(valeur: $n): JsonElement = JsonObject(emptyMap())"
    }
    val declarations = champs.map { champ ->
        champ.cles(
            "name", "description", "required", "nullable", "type", "evidence", "allowed_values",
            "constraints", "format"
        )
        val t = type(champ.obj("type"))
        val declaration = when {
            champ.bool("required") -> t + if (champ.bool("nullable")) "?" else ""
            champ.bool("nullable") -> "Champ<$t> = Champ.Absent"
            else -> "$t? = null"
        }
        "val ${membre(champ.txt("name"))}: $declaration"
    }
    if (modele.contientFichierDirect()) {
        return "data class $n(\n    ${declarations.joinToString(",\n    ")},\n) {\n" +
            "    override fun toString() = ${q(n)}\n}"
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
        |internal fun lire$n(brut: JsonElement): $n {
        |    val objet = brut.jsonObject
        |    $fermeture
        |    return $n(
        |        $lecture,
        |    )
        |}
        |internal fun ecrire$n(valeur: $n): JsonElement = buildJsonObject {
        |    $ecriture
        |}
    """.trimMargin()
}
