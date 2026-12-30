package atelier.fabrication

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal fun Contrat.operation(op: JsonObject): String {
    op.cles(
        "id", "service_id", "status", "description", "method", "path", "access", "request",
        "responses", "tags", "evidence"
    )
    require(op.txt("service_id") == service.txt("id")) { "service inconnu" }
    val id = op.txt("id")
    val fonction = membre(id)
    require(id !in setOf("session", "peut", "fermerTransport", "fil")) { "nom réservé" }
    val chemin = op.txt("path")
    val verbe = op.txt("method")
    require(cheminValide(chemin)) { "chemin statique attendu : $chemin" }
    require(verbe in setOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS")) {
        "verbe $verbe inconnu"
    }
    val acces = op.obj("access")
    acces.cles("mode", "permissions", "security_scheme_ids")
    val permissions = acces.textes("permissions")
    val schemes = acces.textes("security_scheme_ids")
    val droit = when (acces.txt("mode")) {
        "public" -> {
            require(schemes.isEmpty() && permissions.isEmpty()) { "accès public contradictoire" }
            "null"
        }

        "authenticated", "authorized" -> {
            require(session != null) { "accès Bearer sans session.json" }
            require(securites.getValue(schemes.single()).txt("kind") == "bearer") {
                "seul Bearer est pris en charge : $schemes"
            }
            require((acces.txt("mode") == "authorized") == permissions.isNotEmpty()) {
                "droits incohérents : $permissions"
            }
            "setOf(${permissions.joinToString(", ") { "Droit.${droits.getValue(it)}" }})"
        }

        else -> error("mode d’accès non pris en charge")
    }
    val requete = op.obj("request")
    requete.cles("parameters", "body")
    val arguments = linkedMapOf<String, String>()
    val query = requete.liste("parameters").map { param ->
        val cle = param.txt("name")
        contexte("paramètre $cle") {
            param.cles("name", "in", "description", "required", "type", "evidence", "constraints")
            val ref = param.obj("type")
            require(param.txt("in") == "query" && ref.txt("kind") == "primitive") {
                "seul un paramètre de requête scalaire est pris en charge"
            }
            val n = membre(cle)
            val t = type(ref)
            val obligatoire = param.bool("required")
            require(arguments.put(n, t + if (obligatoire) "" else "? = null") == null) {
                "paramètre dupliqué"
            }
            val encode = contraintes(param, ecrire(ref, "element"))
            "${q(
                cle
            )} to $n${if (obligatoire) "." else "?."}let { element -> ($encode).jsonPrimitive.content }"
        }
    }
    fun argument(n: String, t: String) =
        require(arguments.put(membre(n), t) == null) { "paramètre dupliqué : $n" }
    val contenu = if ("body" !in requete) {
        "null"
    } else {
        val corps = requete.obj("body")
        corps.cles("required", "media_types", "model_id", "evidence")
        val modele = modeles.getValue(corps.txt("model_id"))
        val n = nom(modele.txt("id"))
        require(modele.txt("id") != session?.modele) { "corps réservé à l’ouverture de session" }
        when (val media = corps.textes("media_types").single()) {
            "application/json" -> {
                require(!modele.binaire()) { "modèle binaire employé hors multipart" }
                val obligatoire = corps.bool("required")
                argument("corps", n + if (obligatoire) "" else "? = null")
                if (obligatoire) {
                    "corpsJson(ecrire$n(corps))"
                } else {
                    "corps?.let { corpsJson(ecrire$n(it)) }"
                }
            }

            "multipart/form-data" -> {
                require(corps.bool("required") && modele.binaire()) {
                    "multipart : un seul fichier obligatoire est pris en charge"
                }
                val champ = modele.champs().single()
                require(
                    champ.bool("required") && !champ.bool("nullable") && "constraints" !in champ &&
                        "format" !in champ
                )
                argument("nom", "String")
                argument("octets", "ByteArray")
                "piece(${q(champ.txt("name"))}, nom, octets)"
            }

            else -> error("média de requête non pris en charge : $media")
        }
    }
    val responses = op.liste("responses")
    require(
        responses.map {
            it.entier("status")
        }.distinct().size == responses.size
    ) { "statuts dupliqués" }
    val succes = responses.single { it.txt("outcome") == "success" }
    val producteur = id == session?.ouvrir
    val type = if (producteur ||
        "body" !in succes
    ) {
        "Unit"
    } else {
        nom(succes.obj("body").txt("model_id"))
    }
    val branches = responses.joinToString("\n        ") { rep ->
        val statut = rep.entier("status")
        contexte("HTTP $statut") {
            val ok = rep.txt("outcome") == "success"
            require(
                if (ok) {
                    statut in 200..299
                } else {
                    statut in 400..599 &&
                        rep.txt("outcome") == "error"
                }
            ) { "statut non pris en charge" }
            val resultat = if ("body" !in rep) {
                if (ok) {
                    "ResultatAppel.Succes(rep.vide())"
                } else {
                    "rep.vide().let { ResultatAppel.Refus($statut, Motif.SansMotif) }"
                }
            } else {
                val corps = rep.obj("body")
                corps.cles("media_type", "model_id", "envelope", "evidence")
                val enveloppe = corps.obj("envelope")
                enveloppe.cles("kind")
                require(enveloppe.txt("kind") == "none") { "enveloppe non prise en charge" }
                val media = corps.txt("media_type")
                require(
                    media in setOf("application/json", "application/problem+json") &&
                        statut !in setOf(204, 205)
                )
                val modele = modeles.getValue(corps.txt("model_id"))
                require(
                    !modele.binaire() && (modele.txt("id") != session?.modele || (producteur && ok))
                )
                val lu = "lire${nom(modele.txt("id"))}(rep.json(${q(media)}))"
                when {
                    ok && producteur -> "ResultatAppel.Succes(rep.ouvrir(projeter($lu)))"
                    ok -> "ResultatAppel.Succes($lu)"
                    else -> refus(statut, modele, lu)
                }
            }
            "$statut -> $resultat"
        }
    }
    val signature = arguments.entries.joinToString(", ") { "${it.key}: ${it.value}" }
    return """
        |suspend fun $fonction($signature): ResultatAppel<$type, Motif> =
        |    fil.appel(${q(verbe)}, ${q(chemin)}, $droit, ${id == session?.fermer},
        |        { listOf<Pair<String, String?>>(${query.joinToString(", ")}) to $contenu },
        |    ) { rep ->
        |        when (rep.statut) {
        |${branches.prependIndent("            ")}
        |            else -> ResultatAppel.HorsContrat(rep.statut)
        |        }
        |    }
    """.trimMargin()
}

private fun Contrat.refus(statut: Int, modele: JsonObject, lire: String): String {
    val champs = modele.champs().associateBy { it.txt("name") }
    val type = champs.getValue("type")
    require(type.bool("required") && !type.bool("nullable") && type(type.obj("type")) == "String") {
        "motif type textuel requis"
    }
    val motifsDeclares = type["allowed_values"]?.let { type.textes("allowed_values") }
    val motif = if (motifsDeclares == null) {
        "Motif.Code(rep.cacher(probleme.type))"
    } else {
        val nom = "motif${nom(modele.txt("id"))}"
        if (nom !in lireMotifs) {
            val branches = motifsDeclares.joinToString("\n    ") { code ->
                val constant = motifs.getOrPut(code) { enumNom(code) }
                require(motifs.values.distinct().size == motifs.size) {
                    "collision de motifs : $motifs"
                }
                "${q(code)} -> Motif.$constant"
            }
            lireMotifs[nom] = """
                |private fun $nom(code: String): Motif = when (code) {
                |    $branches
                |    else -> error("motif inconnu")
                |}
            """.trimMargin()
        }
        "$nom(probleme.type)"
    }
    val statutCorps = champs["status"]?.let {
        require(type(it.obj("type")) == "Int" && it.bool("required") && !it.bool("nullable"))
        "require(probleme.status == $statut); "
    }.orEmpty()
    val erreurs = champs["errors"]?.let {
        val ref = it.obj("type")
        require(
            ref.txt("kind") == "array" && "items_nullable" !in ref &&
                (it.bool("required") || !it.bool("nullable"))
        ) {
            "errors : liste d’erreurs de champ attendue"
        }
        val element = ref.obj("items")
        require(element.txt("kind") == "model")
        val structure = modeles.getValue(element.txt("model_id")).champs().associateBy { champ ->
            champ.txt("name")
        }
        for (cle in listOf("field", "message")) {
            val champ = structure.getValue(cle)
            require(
                type(champ.obj("type")) == "String" && champ.bool("required") &&
                    !champ.bool("nullable")
            )
        }
        ", probleme.errors.orEmpty().map { ErreurChamp(rep.cacher(it.field), rep.cacher(it.message)) }"
    }.orEmpty()
    return "$lire.let { probleme -> ${statutCorps}ResultatAppel.Refus($statut, $motif$erreurs) }"
}
