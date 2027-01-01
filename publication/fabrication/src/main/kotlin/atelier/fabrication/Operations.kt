package atelier.fabrication

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray

private val emplacement = Regex("\\{([A-Za-z_][A-Za-z_0-9.-]*)}")

internal fun Contrat.operation(op: JsonObject): String {
    val id = op.txt("id")
    val fonction = membre(id)
    require(
        id !in
            setOf(
                "session",
                "etape",
                "peut",
                "permetPage",
                "fermerTransport",
                "fil",
                "fermerSession",
                "actualiserSession",
                "reprendreSession",
                "suivreSession",
                "sessionVivante"
            )
    ) {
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
        if (role?.conditionnelle == true) {
            continue
        }
        val cle = param.txt("name")
        val brut = param.obj("type")
        val ref = dereferencer(brut)
        val obligatoire = param.bool("required")
        val type = type(ref)
        val position = param.txt("in")
        val nomArgument = if (nomsRepetees.getValue(cle) > 1 ||
            (
                "body" in requete &&
                    cle in setOf("corps", "nom", "octets", "code", "reference", "fichier")
                )
        ) {
            val prefixe = if (position == "path") "chemin" else "requete"
            prefixe + cle.replaceFirstChar(Char::uppercaseChar)
        } else {
            cle
        }
        val n = argument(nomArgument, type + if (obligatoire) "" else "? = null")
        when (position) {
            "path" -> {
                accepte(ref.scalaire()) { "paramètre de chemin non scalaire : $cle" }
                segments[cle] = "segment($n)"
            }

            "query" -> {
                val style = param.option("style") ?: "form"
                val explode = if ("explode" in param) param.bool("explode") else style == "form"
                query += when {
                    ref.scalaire() && style == "form" -> "parametre(${q(cle)}, $n)"

                    ref.txt("kind") == "array" && ref.obj("items").scalaire() &&
                        "items_nullable" !in ref -> {
                        val separateur = when (style) {
                            "form" -> ","
                            "spaceDelimited" -> "%20"
                            "pipeDelimited" -> "%7C"
                            else -> throw NonPrisEnCharge("style de requête $style : $cle")
                        }
                        accepte(!explode || style == "form") {
                            "explode incompatible avec $style : $cle"
                        }
                        "liste(${q(cle)}, $n, ${if (explode) "null" else q(separateur)})"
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

    var pieceSimple = false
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
                    val serie = serialiseurModele(modele)
                    if (obligatoire) {
                        "corpsJson($serie, corps)"
                    } else {
                        "corps?.let { corpsJson($serie, it) }"
                    }
                }
            }

            "multipart/form-data" -> {
                accepte(modele.txt("kind") == "object" && "additional_properties" !in modele) {
                    "multipart : objet à champs déclarés requis"
                }
                if (obligatoire && modele.binaireSimple()) {
                    argument("fichier", "PieceJointe")
                    pieceSimple = true
                    "formulaire(${q(modele.champs().single().txt("name"))} to fichier)"
                } else {
                    val n = utiliser(modele.txt("id"), json = false)
                    argument("corps", n + if (obligatoire) "" else "? = null")
                    val pieces = modele.champs().joinToString(", ") { champ ->
                        val nomChamp = champ.txt("name")
                        val champKotlin = "valeur.${membre(nomChamp)}"
                        val ref = champ.obj("type")
                        val nullable = champ.bool("nullable")
                        val valeur = if (ref.contientFichier()) {
                            if (nullable &&
                                champ.bool("required")
                            ) {
                                "$champKotlin ?: JsonNull"
                            } else {
                                champKotlin
                            }
                        } else {
                            val serie = serialiseur(ref)
                            when {
                                champ.bool("required") ->
                                    "partie($serie${if (nullable) ".nullable" else ""}, $champKotlin)"

                                nullable -> "partieChamp($serie, $champKotlin)"

                                else -> "$champKotlin?.let { partie($serie, it) }"
                            }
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
    val succes = responses.filter {
        it.txt("outcome") == "success" &&
            (role?.conditionnelle != true || it.entier("status") != 304)
    }
    accepte(succes.isNotEmpty()) { "aucun succès déclaré" }
    val branches = succes.map { rep ->
        contexte("HTTP ${rep.entier("status")}") { succes(rep, role) }
    }
    val types = branches.map { it.first }.distinct()
    accepte(types.size == 1) { "succès de types différents : $types" }
    val signature = arguments.entries.joinToString(", ") { "${it.key}: ${it.value}" }
    val adresse = if (multiple) {
        "this.adresseService"
    } else {
        "this.adresses.getValue(${q(
            identifiant
        )})"
    }
    val action = role?.action?.let { "action = $it, " }.orEmpty()
    val motiver = motiver(id, responses)
    val preparation = if (contenu != "null" || query.isNotEmpty()) {
        val reference = if (role?.reference == true) "reference" else "_"
        "preparer = { $reference -> Pair({ ${query.joinToString("; ")} }, $contenu) },"
    } else {
        ""
    }
    val lectures = branches.map { it.second }.distinct()
    val lecture = if (lectures.size == 1) {
        lectures.single()
    } else {
        val defaut = lectures.joinToString(
            ", ",
            prefix = "rep.selonFormat(",
            postfix = ")"
        ) { "{ $it }" }
        succes.zip(branches).joinToString(
            "\n            ",
            prefix = "when (rep.statut) {\n            ",
            postfix = "\n            else -> $defaut\n        }"
        ) { (rep, branche) -> "${rep.entier("status")} -> ${branche.second}" }
    }
    val decoder = if (role?.conditionnelle == true) {
        "if (rep.statut == 304) Unit else { $lecture }"
    } else {
        lecture
    }
    val rep = if ("rep." in decoder) "rep" else "_"
    val resultat = if (decoder == "Unit") "{}" else "{ $rep ->\n        $decoder\n    }"
    val surcharge = if (pieceSimple) {
        val autres = arguments.filterKeys { it != membre("fichier") }
        val parametresOctets = (
            autres.map { "${it.key}: ${it.value}" } +
                listOf("nom: String", "octets: ByteArray")
            ).joinToString(", ")
        val transfert = (autres.keys + "Fichier(nom, octets)").joinToString(", ")
        "\n\nsuspend fun $fonction($parametresOctets) = $fonction($transfert)"
    } else {
        ""
    }
    val sansCorps = succes.filter { "body" !in it }.map { it.entier("status") }
    val corpsSucces = when (sansCorps.size) {
        0 -> ""
        succes.size -> "corpsSucces = { false }, "
        else -> "corpsSucces = { it !in setOf(${sansCorps.joinToString()}) }, "
    }
    val verbe = op.txt("method")
    val cle = "$identifiant:$id"
    val reponses = succes.mapIndexed { index, rep ->
        reponseEssai(fonction, cle, rep, index, succes.size)
    }
    reponsesEssai.addAll(reponses)
    appels["$proprietaireJvm ${fonction.trim('`')}"] = "$cle\t" +
        if (verbe in setOf("GET", "HEAD", "OPTIONS", "TRACE")) "lecture" else "écriture"
    val sortie = role?.sortie == true
    val appel = """
        |fil.appel(${q(cle)}, ${q(verbe)}, { $cheminKotlin }, $droit, $sortie,
        |    Motif.SansMotif, $motiver, adresse = $adresse, $action$corpsSucces$preparation
        |) $resultat
    """.trimMargin()
    val execution = when {
        sortie -> "fil.sortir {\n${appel.prependIndent("    ")}\n}"

        role?.actualisation == true ->
            "fil.actualiser {\n${appel.prependIndent("    ")}\n}"

        else -> appel
    }
    return "suspend fun $fonction($signature): ResultatAppel<${types.single()}, Motif> =\n" +
        execution.prependIndent("    ") + surcharge
}

private fun Contrat.succes(rep: JsonObject, role: RoleSession?): Pair<String, String> {
    val statut = rep.entier("status")
    val corps = rep["body"] as? JsonObject
    val media = corps?.txt("media_type")
    val id = corps?.txt("model_id")
    val enveloppe = corps?.obj("envelope")
    val pointeur = when (enveloppe?.txt("kind")) {
        null, "none" -> ""

        "object", "status-object" -> ", pointeur = " + q(
            "/" + enveloppe.txt("data_field").replace("~", "~0").replace("/", "~1")
        )

        else -> throw NonPrisEnCharge("enveloppe de succès inconnue")
    }
    val brut = media?.let { "rep.json(${q(it)}$pointeur)" }
    val special = role?.decoder(this, statut, brut)
    val (type, lu) = when {
        special != null -> "Unit" to special

        corps == null -> "Unit" to "Unit"

        media!!.estJson() -> {
            val n = utiliser(requireNotNull(id))
            val serie = serialiseurModele(modeles.getValue(id))
            val valeur = "rep.json(${q(media)}, $serie$pointeur)"
            n to valeur
        }

        enveloppe!!.txt("kind") == "none" && '*' !in media ->
            "Fichier" to "rep.fichier(${q(media)})"

        else -> throw NonPrisEnCharge("média de succès : $media")
    }
    return type to lu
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

internal fun String.estJson() = this == "application/json" || endsWith("+json")

internal fun Contrat.dereferencer(ref: JsonObject): JsonObject {
    if (ref.txt("kind") != "model") return ref
    val modele = modeles.getValue(ref.txt("model_id"))
    return when (modele.txt("kind")) {
        "scalar" -> modele.obj("type")
        "array" -> modele.tableau()
        else -> ref
    }
}

private fun JsonObject.scalaire() =
    txt("kind") == "primitive" && txt("name") !in setOf("binary", "null", "json")
