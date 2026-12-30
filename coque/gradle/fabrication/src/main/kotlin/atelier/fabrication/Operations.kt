package atelier.fabrication

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray

private val emplacement = Regex("\\{([A-Za-z_][A-Za-z_0-9.-]*)}")

internal fun Contrat.operation(op: JsonObject): String {
    val id = op.txt("id")
    val fonction = membre(id)
    require(id !in setOf("session", "etape", "peut", "fermerTransport", "fil")) {
        "nom réservé : $id"
    }
    val role = session?.role(this, id)
    val acces = op.obj("access")
    val schemes = acces.textes("security_scheme_ids")
    val permissions = acces.textes("permissions")
    val droit = if (acces.txt("mode") == "public") {
        "null"
    } else {
        accepte(session != null) { "accès protégé sans protocole de session" }
        accepte(schemes.size == 1 && securites.getValue(schemes.single()).txt("kind") == "bearer") {
            "seul un schéma Bearer est pris en charge"
        }
        accepte(session!!.projette(permissions)) { "droits sans projection : $permissions" }
        "setOf(${permissions.joinToString(", ") { "Droit.${droits.getValue(it)}" }})"
    }
    val requete = op.obj("request")
    val arguments = linkedMapOf<String, String>()
    val query = mutableListOf<String>()
    val segments = mutableMapOf<String, String>()
    fun argument(cle: String, type: String): String = membre(cle).also {
        require(arguments.put(it, type) == null) { "paramètre dupliqué : $cle" }
    }
    val parametres = requete.liste("parameters")
    val nomsRepetees = parametres.groupingBy { it.txt("name") }.eachCount()
    for (param in parametres) {
        val cle = param.txt("name")
        val brut = param.obj("type")
        val ref = dereferencer(brut)
        val obligatoire = param.bool("required")
        val type = type(ref)
        val position = param.txt("in")
        val nomArgument = if (nomsRepetees.getValue(cle) > 1 ||
            ("body" in requete && cle in setOf("corps", "nom", "octets", "code", "reference"))
        ) {
            val prefixe = if (position == "path") "chemin" else "requete"
            prefixe + cle.replaceFirstChar(Char::uppercaseChar)
        } else {
            cle
        }
        val n = argument(nomArgument, type + if (obligatoire) "" else "? = null")
        val encode = contraintes(param, ecrire(ref, "element"))
        val fil = "$n${if (obligatoire) "." else "?."}let { element -> $encode }"
        when (position) {
            "path" -> {
                accepte(ref.scalaire()) { "paramètre de chemin non scalaire : $cle" }
                segments[cle] = "segment(($fil).jsonPrimitive.content)"
            }

            "query" -> {
                val cleEncodee = "composant(${q(cle)})"
                val style = param.option("style") ?: "form"
                val explode = if ("explode" in param) param.bool("explode") else style == "form"
                when {
                    ref.scalaire() && style == "form" ->
                        query += "($fil)?.let { append($cleEncodee, " +
                            "composant(it.jsonPrimitive.content)) }"

                    ref.txt("kind") == "array" && ref.obj("items").scalaire() &&
                        "items_nullable" !in ref -> {
                        val valeurs = "it.jsonArray.map { item -> " +
                            "composant(item.jsonPrimitive.content) }"
                        val delimiter = when (style) {
                            "form" -> ","
                            "spaceDelimited" -> "%20"
                            "pipeDelimited" -> "%7C"
                            else -> throw NonPrisEnCharge("style de requête $style : $cle")
                        }
                        accepte(!explode || style == "form") {
                            "explode incompatible avec $style : $cle"
                        }
                        query += if (explode) {
                            "($fil)?.let { appendAll($cleEncodee, $valeurs) }"
                        } else {
                            "($fil)?.let { append($cleEncodee, ($valeurs).joinToString(${q(
                                delimiter
                            )})) }"
                        }
                    }

                    else -> throw NonPrisEnCharge(
                        "paramètre de requête non scalaire ou liste non encodable : $cle"
                    )
                }
            }

            else -> throw NonPrisEnCharge("paramètre ${param.txt("in")} : $cle")
        }
    }
    val chemin = op.txt("path")
    accepte(cheminValide(emplacement.replace(chemin, "parametre"))) {
        "chemin non canonique : $chemin"
    }
    val cheminKotlin = buildList {
        var position = 0
        for (match in emplacement.findAll(chemin)) {
            add(q(chemin.substring(position, match.range.first)))
            add(segments.getValue(match.groupValues[1]))
            position = match.range.last + 1
        }
        if (position < chemin.length) add(q(chemin.substring(position)))
    }.joinToString(" + ")

    val contenu = requete["body"]?.let {
        val corps = it as JsonObject
        val modele = modeles.getValue(corps.txt("model_id"))
        val obligatoire = corps.bool("required")
        accepte(corps.textes("media_types").size == 1) { "plusieurs médias de requête" }
        when (val media = corps.textes("media_types").single()) {
            "application/json" -> {
                val charge = role?.corps
                if (charge != null) {
                    if (charge.code != null) argument("code", "String")
                    charge.source
                } else {
                    val n = utiliser(modele.txt("id"))
                    argument("corps", n + if (obligatoire) "" else "? = null")
                    if (obligatoire) {
                        "corpsJson(ecrire$n(corps))"
                    } else {
                        "corps?.let { corpsJson(ecrire$n(it)) }"
                    }
                }
            }

            "multipart/form-data" -> {
                accepte(modele.txt("kind") == "object" && "additional_properties" !in modele) {
                    "multipart : objet à champs déclarés requis"
                }
                if (obligatoire && modele.binaireHistorique()) {
                    argument("nom", "String")
                    argument("octets", "ByteArray")
                    "piece(${q(modele.champs().single().txt("name"))}, nom, octets)"
                } else {
                    val n = utiliser(modele.txt("id"), json = false)
                    argument("corps", n + if (obligatoire) "" else "? = null")
                    val pieces = modele.champs().joinToString(", ") { champ ->
                        val nomChamp = champ.txt("name")
                        val champKotlin = "valeur.${membre(nomChamp)}"
                        val ref = champ.obj("type")
                        val encodage = if (ref.contientFichier()) {
                            "element"
                        } else {
                            contraintes(champ, ecrire(ref, "element"))
                        }
                        val valeur = when {
                            champ.bool("required") && champ.bool("nullable") ->
                                "$champKotlin?.let { element -> $encodage } ?: JsonNull"

                            champ.bool("required") -> "$champKotlin.let { element -> $encodage }"

                            champ.bool("nullable") ->
                                "($champKotlin as? Champ.Present)?.let { it.valeur?.let { element -> $encodage } ?: JsonNull }"

                            else -> "$champKotlin?.let { element -> $encodage }"
                        }
                        "${q(nomChamp)} to ($valeur)"
                    }
                    "corps${if (obligatoire) "." else "?."}let { valeur -> formulaire($pieces) }"
                }
            }

            else -> throw NonPrisEnCharge("média de requête : $media")
        }
    } ?: "null"

    val responses = op.liste("responses")
    val succes = responses.filter { it.txt("outcome") == "success" }
    accepte(succes.isNotEmpty()) { "aucun succès déclaré" }
    val branches = succes.map { rep ->
        contexte("HTTP ${rep.entier("status")}") { succes(rep, role) }
    }
    val types = branches.map { it.first }.distinct()
    accepte(types.size == 1) { "succès de types différents : $types" }
    val signature = arguments.entries.joinToString(", ") { "${it.key}: ${it.value}" }
    val adresse = if (multiple) "adresse = ${q(base)}, " else ""
    val action = role?.action?.let { "action = $it, " }.orEmpty()
    val motiver = motiver(id, responses)
    val requetes = if (query.isEmpty()) "{}" else "{ ${query.joinToString("; ")} }"
    val lire = branches.joinToString("\n") { it.second }
    return """
        |suspend fun $fonction($signature): ResultatAppel<${types.single()}, Motif> =
        |    fil.appel(${q(op.txt("method"))}, { $cheminKotlin }, $droit, ${role?.sortie == true},
        |        Motif.SansMotif, $motiver, $adresse${action}preparer = { ${if (role?.reference == true) "reference" else "_"} ->
        |            Pair($requetes, $contenu)
        |        },
        |    ) { rep ->
        |        when (rep.statut) {
        |${lire.prependIndent("            ")}
        |            else -> ResultatAppel.HorsContrat(rep.statut)
        |        }
        |    }
    """.trimMargin()
}

private fun Contrat.succes(rep: JsonObject, role: RoleSession?): Pair<String, String> {
    val statut = rep.entier("status")
    val corps = rep["body"] as? JsonObject
    val media = corps?.txt("media_type")
    val id = corps?.txt("model_id")
    val enveloppe = corps?.obj("envelope")
    val brut = media?.let { "rep.json(${q(it)})" }?.let {
        when (enveloppe?.txt("kind")) {
            "none" -> it

            "object", "status-object" -> "requireNotNull($it.pointeur(${q(
                "/" + enveloppe.txt("data_field").replace("~", "~0").replace("/", "~1")
            )}))"

            else -> throw NonPrisEnCharge("enveloppe de succès inconnue")
        }
    }
    val special = role?.decoder(this, statut, brut)
    val (type, lu) = when {
        special != null -> "Unit" to special

        corps == null -> "Unit" to "rep.vide()"

        media!!.estJson() -> {
            val n = utiliser(requireNotNull(id))
            val valeur = "lire$n($brut)"
            n to valeur
        }

        enveloppe!!.txt("kind") == "none" && '*' !in media ->
            "Fichier" to "rep.fichier(${q(media)})"

        else -> throw NonPrisEnCharge("média de succès : $media")
    }
    return type to "$statut -> ResultatAppel.Succes($lu)"
}

private fun Contrat.motiver(id: String, responses: List<JsonObject>): String {
    val branches = responses.filter { it.txt("outcome") == "error" }.mapNotNull { rep ->
        val modele = (rep["body"] as? JsonObject)?.txt("model_id")?.let(modeles::getValue)
        val type = modele?.takeIf { it.txt("kind") == "object" }?.champs()
            ?.firstOrNull { it.txt("name") == "type" }
        val valeurs = type?.get("allowed_values")?.jsonArray.orEmpty().mapNotNull {
            (it as? JsonPrimitive)?.takeIf { valeur -> valeur.isString }?.content
        }
        if (valeurs.isEmpty()) return@mapNotNull null
        val codes = valeurs.joinToString("\n        ") { code ->
            val constante = motifs.getOrPut(code) { enumNom(code) }
            require(motifs.values.distinct().size == motifs.size && constante != "SANS_MOTIF") {
                "collision des motifs : $motifs"
            }
            "${q(code)} -> Motif.$constante"
        }
        "${rep.entier(
            "status"
        )} -> when (code) {\n        $codes\n        else -> Motif.Code(code)\n    }"
    }
    if (branches.isEmpty()) return "{ _, code -> Motif.Code(code) }"
    val fonction = membre("motif_$id")
    lireMotifs[id] = """
        |private fun $fonction(statut: Int, code: String): Motif = when (statut) {
        |    ${branches.joinToString("\n    ")}
        |    else -> Motif.Code(code)
        |}
    """.trimMargin()
    return "::$fonction"
}

internal fun JsonObject.option(cle: String) = if (cle in this) txt(cle) else null

private fun String.estJson() = this == "application/json" || endsWith("+json")

internal fun Contrat.dereferencer(ref: JsonObject): JsonObject {
    if (ref.txt("kind") != "model") return ref
    val modele = modeles.getValue(ref.txt("model_id"))
    return when (modele.txt("kind")) {
        "scalar" -> modele.obj("type")

        "array" -> JsonObject(
            mapOf("kind" to JsonPrimitive("array"), "items" to modele.obj("items"))
        )

        else -> ref
    }
}

private fun JsonObject.scalaire() =
    txt("kind") == "primitive" && txt("name") !in setOf("binary", "null", "json")
