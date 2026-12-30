package atelier.fabrication

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

private val identifiantValide = Regex("[a-z][a-z0-9]*(?:[._-][a-z0-9]+)*")
private val parametre = Regex("[A-Za-z_][A-Za-z_0-9.-]*")
private val statuts = setOf("reference", "planned", "implemented", "verified-live")

internal fun Contrat.verifier() {
    doc.obj("contract").apply {
        cles("id", "title", "version", "status", "description")
        require(
            txt("id").matches(identifiantValide) && txt("title").isNotBlank() &&
                txt("version").matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+")) &&
                txt("status") in statuts &&
                txt("description").isNotBlank()
        ) { "identité de contrat invalide" }
    }
    val sources = doc.liste("sources").map {
        it.cles("id", "kind", "authority", "status", "snapshot_uri", "original_uri", "sha256")
        val id = it.txt("id")
        val sortes = setOf("openapi", "postman", "manual", "legacy-code", "runtime-observation")
        require(
            id.matches(
                identifiantValide
            ) && it.txt("kind") in sortes && it.txt("status") in statuts &&
                it.txt("authority") in setOf("authoritative", "declared", "observational") &&
                it.txt("snapshot_uri").matches(Regex("[A-Za-z0-9._/-]+")) &&
                it.txt("sha256").matches(Regex("[a-f0-9]{64}")) &&
                it.option("original_uri")?.isBlank() != true
        ) { "source invalide : $id" }
        id
    }
    require(sources.isNotEmpty() && sources.distinct().size == sources.size) {
        "sources absentes ou dupliquées"
    }
    fun preuve(objet: JsonObject) {
        val preuves = objet.liste("evidence")
        require(preuves.isNotEmpty()) { "preuves absentes" }
        preuves.forEach {
            it.cles("source_id", "locator")
            require(it.txt("source_id") in sources && it.txt("locator").isNotBlank()) {
                "preuve invalide"
            }
        }
    }
    fun description(objet: JsonObject) {
        require(objet.txt("description").isNotBlank()) { "description vide" }
        preuve(objet)
    }
    fun decrire(objet: JsonObject) {
        require(objet.txt("id").matches(identifiantValide) && objet.txt("status") in statuts) {
            "identifiant ou statut invalide : ${objet.txt("id")}"
        }
        description(objet)
    }
    decrire(service)
    service.cles("id", "status", "description", "evidence", "base_urls", "runtime_binding")
    service.liste("base_urls").forEach {
        it.cles("environment", "url")
        require(it.txt("environment").matches(identifiantValide)) { "environnement invalide" }
    }
    securites.values.forEach {
        it.cles("id", "kind", "status", "description", "evidence")
        decrire(it)
        require(it.txt("kind") in setOf("bearer", "api-key", "cookie", "basic", "oauth2", "other"))
    }
    fun reference(ref: JsonObject) {
        when (ref.txt("kind")) {
            "primitive" -> {
                ref.cles("kind", "name")
                require(
                    ref.txt("name") in
                        setOf(
                            "string", "uuid", "integer", "number", "boolean",
                            "date", "datetime", "binary", "json", "null"
                        )
                )
            }

            "model" -> {
                ref.cles("kind", "model_id")
                require(ref.txt("model_id") in modeles) {
                    "modèle inconnu : ${ref.txt("model_id")}"
                }
            }

            "array" -> {
                ref.cles("kind", "items", "items_nullable")
                require("items_nullable" !in ref || ref.bool("items_nullable"))
                reference(ref.obj("items"))
            }

            else -> error("référence de type invalide : $ref")
        }
    }
    fun contraintes(objet: JsonObject) {
        val bornes = objet["constraints"]?.jsonObject ?: return
        bornes.cles(
            "min_length",
            "max_length",
            "min_items",
            "max_items",
            "minimum",
            "maximum",
            "pattern"
        )
        for ((cle, valeur) in bornes) {
            when (cle) {
                "pattern" -> require(bornes.txt(cle).isNotEmpty())

                "minimum", "maximum" -> require(
                    valeur.toString().toDoubleOrNull()?.isFinite() == true
                )

                else -> require(bornes.entier(cle) >= 0)
            }
        }
    }
    modeles.values.forEach { modele ->
        contexte("modèle ${modele.txt("id")}") {
            decrire(modele)
            modele.cles(
                "id", "kind", "status", "description", "evidence",
                "fields", "items", "type", "additional_properties"
            )
            when (modele.txt("kind")) {
                "object" -> {
                    require("items" !in modele && "type" !in modele)
                    val noms = modele.champs().map { champ ->
                        champ.cles(
                            "name", "description", "required", "nullable", "type",
                            "evidence", "allowed_values", "constraints", "format"
                        )
                        description(champ)
                        champ.bool("required")
                        champ.bool("nullable")
                        reference(champ.obj("type"))
                        contraintes(champ)
                        if ("format" in champ) require(champ.txt("format") == "email")
                        if ("allowed_values" in
                            champ
                        ) {
                            require(champ.getValue("allowed_values").jsonArray.isNotEmpty())
                        }
                        champ.txt("name").also { require(it.matches(parametre)) }
                    }
                    require(noms.distinct().size == noms.size) { "champs dupliqués" }
                    modele["additional_properties"]?.let {
                        if (it !=
                            JsonPrimitive(false)
                        ) {
                            reference(it.jsonObject)
                        }
                    }
                }

                "array", "scalar" -> {
                    val cle = if (modele.txt("kind") == "array") "items" else "type"
                    require(
                        (
                            setOf(
                                "fields",
                                "items",
                                "type",
                                "additional_properties"
                            ) intersect modele.keys
                            ) ==
                            setOf(cle)
                    )
                    reference(modele.obj(cle))
                }

                else -> error("forme de modèle invalide")
            }
        }
    }
    val routes = mutableSetOf<Pair<String, String>>()
    operations.values.forEach { op ->
        contexte("opération ${op.txt("id")}") {
            decrire(op)
            if ("tags" in op) require(op.textes("tags").none(String::isBlank)) { "étiquette vide" }
            op.cles(
                "id", "service_id", "status", "description", "method",
                "path", "access", "request", "responses", "tags", "evidence"
            )
            require(op.txt("service_id") == service.txt("id")) { "service inconnu" }
            val chemin = op.txt("path")
            val methode = op.txt("method")
            require(
                methode in setOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS") &&
                    chemin.startsWith('/')
            )
            require(routes.add(methode to chemin)) { "route dupliquée : $methode $chemin" }
            val acces = op.obj("access")
            acces.cles("mode", "permissions", "security_scheme_ids")
            val permissions = acces.textes("permissions")
            val schemes = acces.textes("security_scheme_ids")
            require(
                schemes.all { it in securites } && schemes.distinct().size == schemes.size &&
                    permissions.distinct().size == permissions.size
            ) { "droits ou sécurités incohérents" }
            require(
                when (acces.txt("mode")) {
                    "public" -> schemes.isEmpty() && permissions.isEmpty()
                    "authenticated" -> schemes.isNotEmpty() && permissions.isEmpty()
                    "authorized" -> schemes.isNotEmpty() && permissions.isNotEmpty()
                    else -> false
                }
            ) { "mode d’accès incohérent" }
            val requete = op.obj("request")
            requete.cles("parameters", "body")
            val chemins = mutableSetOf<String>()
            val parametres = requete.liste("parameters").map {
                it.cles(
                    "name", "in", "description", "required", "type",
                    "evidence", "constraints", "style", "explode"
                )
                description(it)
                reference(it.obj("type"))
                contraintes(it)
                val requis = it.bool("required")
                val cle = it.txt("name")
                val position = it.txt("in")
                require(cle.matches(parametre) && position in setOf("path", "query", "header"))
                if ("style" in it) require(position == "query" && it.txt("style").isNotBlank())
                if ("explode" in it) {
                    require(position == "query")
                    it.bool("explode")
                }
                if (position == "path") {
                    require(requis) { "paramètre de chemin facultatif : $cle" }
                    chemins.add(cle)
                }
                position to cle
            }
            require(parametres.distinct().size == parametres.size) { "paramètres dupliqués" }
            require(
                Regex("\\{([^{}]+)\\}").findAll(chemin).map {
                    it.groupValues[1]
                }.toSet() == chemins &&
                    Regex("\\{[^{}]+\\}").replace(chemin, "").none { it == '{' || it == '}' }
            ) { "paramètres de chemin incohérents : $chemin" }
            requete["body"]?.jsonObject?.let {
                it.cles("required", "media_types", "model_id", "evidence")
                it.bool("required")
                require(it.textes("media_types").isNotEmpty() && it.txt("model_id") in modeles) {
                    "corps de requête invalide"
                }
                preuve(it)
            }
            val codes = op.liste("responses").map {
                it.cles("status", "outcome", "description", "evidence", "body")
                description(it)
                val code = it.entier("status")
                require(
                    when (it.txt("outcome")) {
                        "success" -> code in 200..299
                        "error" -> code in 400..599
                        else -> false
                    }
                ) { "statut HTTP incohérent : $code" }
                it["body"]?.jsonObject?.let { corps ->
                    corps.cles("media_type", "model_id", "envelope", "evidence")
                    require(
                        code !in setOf(204, 205) && corps.txt("media_type").isNotBlank() &&
                            corps.txt("model_id") in modeles
                    ) {
                        "corps de réponse invalide : $code"
                    }
                    preuve(corps)
                    val enveloppe = corps.obj("envelope")
                    enveloppe.cles("kind", "data_field", "error_field", "message_field")
                    require(enveloppe.txt("kind") in setOf("none", "object", "status-object"))
                }
                code
            }
            require(codes.isNotEmpty() && codes.distinct().size == codes.size) {
                "statuts HTTP absents ou dupliqués"
            }
        }
    }
}
