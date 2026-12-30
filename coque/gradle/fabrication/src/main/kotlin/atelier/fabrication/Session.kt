package atelier.fabrication

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

internal class Session(private val contrats: List<Contrat>, doc: JsonObject) {
    private val version = doc.txt("schema_version")
    private val complet = "storage" in doc || "protected_operations" in doc || version == "1.1.0"

    init {
        doc.cles(
            "schema_version", "kind", "storage", "producer", "logout_operation_ref",
            "projection", "menu", "stages", "protected_operations", "challenge"
        )
        require(doc.txt("kind") == "session-protocol" && version in setOf("1.0.0", "1.1.0"))
        require(version == "1.1.0" == ("challenge" in doc)) { "challenge et version incompatibles" }
        if (complet) require(doc.txt("storage") == "tab")
    }

    private fun operation(ref: JsonObject): OperationSession {
        ref.cles("operation_id", "contract_id")
        val contrat = ref.option("contract_id")?.let { id ->
            contrats.singleOrNull { it.id == id } ?: error("contrat de session inconnu : $id")
        } ?: contrats.single().also { require(!complet) { "contract_id requis" } }
        return OperationSession(contrat, contrat.operations.getValue(ref.txt("operation_id")))
    }

    private fun producteur(doc: JsonObject): Producteur {
        doc.cles("operation_ref", "response_status", "result_model_id")
        val op = operation(doc.obj("operation_ref"))
        val reponses = op.operation.liste("responses").filter { it.txt("outcome") == "success" }
        val rep = if (complet || "response_status" in doc) {
            reponses.single { it.entier("status") == doc.entier("response_status") }
        } else {
            reponses.single()
        }
        val corps = rep.obj("body")
        require(corps.txt("media_type").let { it == "application/json" || it.endsWith("+json") })
        val modele = corps.txt("model_id")
        if (complet || "result_model_id" in doc) {
            require(modele == doc.txt("result_model_id")) {
                "modèle du producteur incohérent : ${op.id}"
            }
        }
        return Producteur(op, rep.entier("status"), modele)
    }

    private val roles = linkedMapOf<OperationSession, RoleSession>()
    private fun ajouter(op: OperationSession, role: RoleSession) =
        require(roles.put(op, role) == null) { "rôles de session en collision : ${op.id}" }

    fun role(contrat: Contrat, id: String) =
        roles[OperationSession(contrat, contrat.operations.getValue(id))]

    private val producteur = producteur(doc.obj("producer"))
    val proprietaire = producteur.op.contrat
    private val projection = doc.obj("projection").also {
        it.cles(
            "token_pointer",
            "subject_pointer",
            "menu_pointer",
            "allowed_paths_pointer",
            "permissions_pointer"
        )
    }
    private val menu = doc.obj("menu").also {
        it.cles("label_pointer", "path_pointer", "actions_pointer", "children_pointer")
    }
    private val defi = doc["challenge"]?.jsonObject?.let(::DefinirDefi)
    private val modele = defi?.session ?: producteur.modele
    private val sujetRef = run {
        val sujet = projection.pointeur("subject_pointer")
        val jeton = projection.pointeur("token_pointer")
        require(sujet.isNotEmpty() && jeton != sujet && !jeton.startsWith("$sujet/")) {
            "subject_pointer : le sujet contiendrait le jeton"
        }
        champ(proprietaire, modele, sujet)
    }
    val sujet = proprietaire.type(sujetRef)
    private val etapes = if (complet ||
        "stages" in doc
    ) {
        doc.liste("stages").map(::etape)
    } else {
        emptyList()
    }

    init {
        producteur.op.exigerAcces("public")
        require(
            sujetRef.txt("kind") == "model" &&
                proprietaire.modeles.getValue(sujetRef.txt("model_id")).txt("kind") == "object"
        ) {
            "subject_pointer : objet attendu"
        }
        val ids = etapes.map { it.id }
        require(ids.distinct().size == ids.size) { "étapes de session dupliquées" }
        verifierProjection(proprietaire, modele)
        defi?.let {
            require(
                verifierProjection(it.verification.op.contrat, it.verification.modele) == sujetRef
            ) {
                "projection de vérification incompatible avec le sujet"
            }
        }
        if (complet) verifierOperationsProtegees(doc.liste("protected_operations"))
        ajouter(
            producteur.op,
            RoleSession(reponse = { c, statut, brut ->
                if (defi != null) {
                    defi.decoder(c, statut, brut)
                } else if (statut ==
                    producteur.statut
                ) {
                    "rep.ouvrir(${projectionDepuis(c)}(${requireNotNull(brut)}))"
                } else {
                    null
                }
            })
        )
        doc["logout_operation_ref"]?.jsonObject?.let {
            val op = operation(it)
            op.exigerAcces("authenticated")
            require(
                op.operation.liste("responses").any { rep ->
                    rep.txt("outcome") == "success"
                }
            ) {
                "logout_operation_ref : succès requis"
            }
            ajouter(op, RoleSession(sortie = true))
        }
        etapes.forEach { etape ->
            val effet = "ActionSession(etape = ${q(etape.id)}, reconnecter = ${etape.reconnecter})"
            ajouter(
                etape.producteur.op,
                RoleSession(action = effet, reponse = { _, statut, brut ->
                    if (statut != etape.producteur.statut) {
                        null
                    } else {
                        val test = etape.condition?.let { (p, valeur) ->
                            "require(${requireNotNull(
                                brut
                            )}.pointeur(${q(p)}) == JsonPrimitive($valeur)); "
                        }.orEmpty()
                        "run { ${test}rep.terminer() }"
                    }
                })
            )
        }
        defi?.installer()
    }

    private fun verifierOperationsProtegees(entrees: List<JsonObject>) {
        val vues = mutableSetOf<OperationSession>()
        entrees.forEach {
            it.cles(
                "contract_id",
                "service_id",
                "operation_id",
                "method",
                "path",
                "security_scheme_id"
            )
            val op = operation(
                JsonObject(
                    it.filterKeys { cle ->
                        cle in
                            setOf("contract_id", "operation_id")
                    }
                )
            )
            val access = op.operation.obj("access")
            require(
                vues.add(op) && it.txt("service_id") == op.contrat.service.txt("id") &&
                    it.txt("method") == op.operation.txt("method") &&
                    it.txt("path") == op.operation.txt("path") &&
                    access.txt("mode") != "public" &&
                    it.txt("security_scheme_id") in access.textes("security_scheme_ids")
            ) { "opération protégée incohérente : ${op.id}" }
        }
    }

    private fun verifierProjection(contrat: Contrat, modele: String): JsonObject {
        fun ref(racine: String, doc: JsonObject, cle: String) =
            champ(contrat, racine, doc.pointeur(cle))
        fun type(racine: String, doc: JsonObject, cle: String, type: String) =
            require(contrat.type(ref(racine, doc, cle)) == type) { "$cle : $type attendu" }
        type(modele, projection, "token_pointer", "String")
        type(modele, projection, "allowed_paths_pointer", "List<String>")
        if ("permissions_pointer" in
            projection
        ) {
            type(modele, projection, "permissions_pointer", "List<String>")
        }
        val liste = ref(modele, projection, "menu_pointer")
        require(liste.txt("kind") == "array") { "menu_pointer : liste attendue" }
        val item = liste.obj("items").txt("model_id")
        type(item, menu, "label_pointer", "String")
        type(item, menu, "path_pointer", "String")
        if ("actions_pointer" in menu) type(item, menu, "actions_pointer", "List<String>")
        if ("children_pointer" in menu) {
            val enfants = ref(item, menu, "children_pointer")
            require(enfants.txt("kind") == "array" && enfants.obj("items").txt("kind") == "model") {
                "children_pointer : liste d’objets attendue"
            }
        }
        etapes.forEach {
            val champ = ref(modele, it.predicat, "pointer")
            if (it.predicat.txt("operator") == "is-true") require(contrat.type(champ) == "Boolean")
        }
        return ref(modele, projection, "subject_pointer")
    }

    fun projette(droits: List<String>) = droits.all { droit ->
        if ('#' in droit && "actions_pointer" in menu) {
            val chemin = droit.substringBefore('#')
            val action = droit.substringAfter('#')
            val route =
                chemin == "/" || chemin.matches(Regex("/(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_-]+"))
            route && action.isNotEmpty() && action.none { it.isWhitespace() || it.isISOControl() }
        } else {
            "permissions_pointer" in projection
        }
    }

    fun source(): String {
        proprietaire.utiliser(sujetRef.txt("model_id"))
        fun projeter(cle: String) = "valeur.pointeur(${q(projection.pointeur(cle))})"
        fun menu(cle: String) = menu.option(cle)?.let(::q) ?: "null"
        val permissions = if ("permissions_pointer" in projection) {
            "textes(requireNotNull(${projeter("permissions_pointer")}))"
        } else {
            "emptyList<String>()"
        }
        val codes = if ("actions_pointer" in menu) {
            "permissions.filterNot { it.startsWith('/') && '#' in it } + codesMenu(menu)"
        } else {
            "permissions"
        }
        val stages = etapes.joinToString(", ") {
            val attendu = if (it.predicat.txt("operator") ==
                "is-null"
            ) {
                "JsonNull"
            } else {
                "JsonPrimitive(true)"
            }
            "${q(
                it.id
            )}.takeIf { valeur.pointeur(${q(it.predicat.pointeur("pointer"))}) == $attendu }"
        }
        return """
            |internal fun projeter(valeur: JsonElement): Connexion<$sujet, Droit> {
            |    val jeton = texte(requireNotNull(${projeter("token_pointer")}))
            |    val chemins = textes(requireNotNull(${projeter("allowed_paths_pointer")})).toSet()
            |    val menu = menus(${projeter("menu_pointer")}, chemins, ${menu("label_pointer")},
            |        ${menu(
            "path_pointer"
        )}, ${menu("actions_pointer")}, ${menu("children_pointer")})
            |    val permissions = $permissions
            |    val codes = $codes
            |    val droits = Droit.entries.filter { it.code in codes }.toSet()
            |    val etapes = listOfNotNull<String>($stages)
            |    return Connexion(jeton, SessionActive(lire$sujet(requireNotNull(${projeter(
            "subject_pointer"
        )})), menu, droits), etapes)
            |}
        """.trimMargin()
    }

    private fun projectionDepuis(contrat: Contrat) =
        if (contrat === proprietaire) "projeter" else "${proprietaire.paquet}.projeter"

    private fun etape(doc: JsonObject): Etape {
        doc.cles("id", "predicate", "completion")
        val id = doc.txt("id")
        require(id.matches(Regex("[a-z][a-z0-9]*(?:[._-][a-z0-9]+)*"))) { "étape invalide : $id" }
        val predicat = doc.obj("predicate").also {
            it.cles("pointer", "operator")
            it.pointeur("pointer")
            require(it.txt("operator") in setOf("is-null", "is-true"))
        }
        val fin = doc.obj("completion")
        fin.cles("producer", "effect", "result_condition")
        val resultat = producteur(fin.obj("producer"))
        require(
            resultat.op.operation.obj("access").txt("mode") in setOf("authenticated", "authorized")
        )
        val effet = fin.txt("effect")
        require(effet in setOf("acknowledge", "clear-and-reconnect"))
        val condition = fin["result_condition"]?.jsonObject?.let {
            it.cles("pointer", "equals")
            val pointeur = it.pointeur("pointer")
            require(
                resultat.op.contrat.type(champ(resultat.op.contrat, resultat.modele, pointeur)) ==
                    "Boolean"
            )
            pointeur to it.bool("equals")
        }
        return Etape(id, predicat, resultat, effet == "clear-and-reconnect", condition)
    }

    private inner class DefinirDefi(private val doc: JsonObject) {
        init {
            doc.cles(
                "envelope_pointer", "username_field", "password_field", "challenge_status",
                "challenge_model_id", "session_model_id", "selection", "reference",
                "lifetime_seconds_pointer", "verification", "resend"
            )
            doc.pointeur("envelope_pointer")
        }

        val session = doc.txt("session_model_id")
        private val modeleDefi = doc.txt("challenge_model_id")
        private val statut = doc.entier("challenge_status")
        private val utilisateur = doc.txt("username_field")
        private val motDePasse = doc.txt("password_field")
        private val selection = doc.obj("selection")
        private val origine = doc.obj("reference")
        private val verificationDoc = doc.obj("verification")
        val verification = producteur(verificationDoc.obj("producer"))
        private val renvoi = doc["resend"]?.jsonObject

        init {
            val corps = proprietaire.modeles.getValue(
                producteur.op.operation.obj("request").obj("body").txt("model_id")
            )
            verifierChamps(corps, listOf(utilisateur, motDePasse), exact = false)
            require(
                producteur.op.operation.liste("responses").any {
                    it.entier("status") == statut &&
                        it.txt("outcome") == "success"
                }
            )
            require(modeleDefi in proprietaire.modeles && session in proprietaire.modeles)
            when (selection.txt("mode")) {
                "status" -> {
                    selection.cles("mode")
                    require(statut != producteur.statut)
                }

                "members" -> {
                    selection.cles(
                        "mode",
                        "challenge_pointer",
                        "session_pointer",
                        "challenge_value"
                    )
                    champ(proprietaire, modeleDefi, selection.pointeur("challenge_pointer"))
                    champ(proprietaire, session, selection.pointeur("session_pointer"))
                    require(selection.txt("challenge_pointer") != selection.txt("session_pointer"))
                }

                "literal" -> {
                    selection.cles("mode", "pointer", "challenge_value", "session_value")
                    champ(proprietaire, modeleDefi, selection.pointeur("pointer"))
                    champ(proprietaire, session, selection.pointeur("pointer"))
                    require(
                        selection.getValue("challenge_value") != selection.getValue("session_value")
                    )
                }

                else -> error("mode de défi inconnu")
            }
            when (origine.txt("source")) {
                "username" -> origine.cles("source")

                "response" -> {
                    origine.cles("source", "pointer")
                    require(
                        proprietaire.type(
                            champ(proprietaire, modeleDefi, origine.pointeur("pointer"))
                        ) ==
                            "String"
                    )
                }

                else -> error("origine du défi inconnue")
            }
            if ("lifetime_seconds_pointer" in doc) {
                require(
                    proprietaire.type(
                        champ(proprietaire, modeleDefi, doc.pointeur("lifetime_seconds_pointer"))
                    ) ==
                        "Int"
                )
            }
        }

        fun decoder(contrat: Contrat, code: Int, brut: String?): String? {
            if (code !in setOf(statut, producteur.statut)) return null
            val b = requireNotNull(brut)
            fun lu(cle: String) = "valeur.pointeur(${q(selection.pointeur(cle))})"
            val choix = when (selection.txt("mode")) {
                "status" -> (code == statut).toString()

                "literal" -> "when (${lu(
                    "pointer"
                )}) { ${literal(
                    selection.getValue("challenge_value") as JsonPrimitive
                )} -> true; " +
                    "${literal(
                        selection.getValue("session_value") as JsonPrimitive
                    )} -> false; else -> error(\"défi incohérent\") }"

                else -> {
                    val egalite = selection["challenge_value"]?.let {
                        "require(!defi || ${lu(
                            "challenge_pointer"
                        )} == ${literal(it as JsonPrimitive)}); "
                    }.orEmpty()
                    "run { val defi = ${lu("challenge_pointer")} != null; " +
                        "require(defi != (${lu("session_pointer")} != null)); ${egalite}defi }"
                }
            }
            val reference = if (origine.txt("source") == "username") {
                "corps.${membre(utilisateur)}"
            } else {
                "texte(requireNotNull(valeur.pointeur(${q(origine.pointeur("pointer"))})))"
            }
            val duree = doc.option("lifetime_seconds_pointer")?.let {
                "valeur.pointeur(${q(it)}).duree().also { require(it > 0) }"
            } ?: "null"
            return "run { val valeur = $b; if ($choix) { val identifiant = $reference; " +
                "require(identifiant.isNotBlank()); " +
                "rep.attendre(Defi(identifiant, EtapeConnexion.CodeRecu($duree))) " +
                "} else rep.ouvrir(${projectionDepuis(contrat)}(valeur)) }"
        }

        fun installer() {
            verificationDoc.cles(
                "producer",
                "reference_field",
                "code_field",
                "length",
                "numeric",
                "expired_status"
            )
            ajouterDefi(verification, verificationDoc, verificationDoc.txt("code_field"))
            renvoi?.let {
                it.cles("producer", "reference_field", "delay_seconds_pointer", "expired_status")
                ajouterDefi(producteur(it.obj("producer")), it, null)
            }
        }

        private fun ajouterDefi(producteur: Producteur, liaison: JsonObject, code: String?) {
            producteur.op.exigerAcces("public")
            val ref = liaison.txt("reference_field")
            val champs = listOfNotNull(ref, code)
            val expiration = liaison["expired_status"]?.let {
                liaison.entier("expired_status").also { require(it in 400..599) }
            }
            val delai = liaison.option("delay_seconds_pointer")?.let {
                q(liaison.pointeur("delay_seconds_pointer"))
            }
            val corps = producteur.op.operation.obj("request").obj("body")
            require(
                corps.bool("required") && corps.textes("media_types") == listOf("application/json")
            )
            verifierChamps(
                producteur.op.contrat.modeles.getValue(corps.txt("model_id")),
                champs,
                exact = true
            )
            val charge = "corpsJson(buildJsonObject { put(${q(ref)}, requireNotNull(reference))" +
                (
                    code?.let {
                        val longueur = liaison.entier("length").also { require(it > 0) }
                        "; put(${q(it)}, codeSaisi(code, $longueur, ${liaison.bool("numeric")}))"
                    }.orEmpty()
                    ) + " })"
            val action = "ActionSession(defi = true, renvoi = ${code == null}, " +
                "expiration = $expiration, attente = $delai)"
            ajouter(
                producteur.op,
                RoleSession(
                    action = action,
                    reference = true,
                    corps = Charge(code, charge),
                    reponse = { c, statut, brut ->
                        if (statut != producteur.statut) {
                            null
                        } else if (code == null) {
                            "Unit"
                        } else {
                            "rep.ouvrir(${projectionDepuis(c)}(${requireNotNull(brut)}))"
                        }
                    }
                )
            )
        }
    }
}

internal class RoleSession(
    val sortie: Boolean = false,
    val action: String? = null,
    val reference: Boolean = false,
    val corps: Charge? = null,
    private val reponse: ((Contrat, Int, String?) -> String?)? = null
) {
    fun decoder(contrat: Contrat, statut: Int, brut: String?): String? =
        reponse?.invoke(contrat, statut, brut)
}

internal class Charge(val code: String?, val source: String)
private data class OperationSession(val contrat: Contrat, val operation: JsonObject) {
    val id = operation.txt("id")
    fun exigerAcces(mode: String) = require(operation.obj("access").txt("mode") == mode) {
        "accès $mode requis pour $id"
    }
}
private class Producteur(val op: OperationSession, val statut: Int, val modele: String)
private class Etape(
    val id: String,
    val predicat: JsonObject,
    val producteur: Producteur,
    val reconnecter: Boolean,
    val condition: Pair<String, Boolean>?
)

private fun JsonObject.pointeur(cle: String) = txt(cle).also {
    require(it.isEmpty() || (it.startsWith('/') && !Regex("~(?![01])").containsMatchIn(it))) {
        "pointeur invalide : $cle"
    }
}

private fun champ(contrat: Contrat, modele: String, pointeur: String): JsonObject =
    contexte("pointeur $pointeur dans $modele") {
        val racine = JsonObject(
            mapOf(
                "kind" to JsonPrimitive("model"),
                "model_id" to JsonPrimitive(modele)
            )
        )
        if (pointeur.isEmpty()) return@contexte racine
        pointeur.drop(1).split('/').fold(racine) { ref, segment ->
            val cle = segment.replace("~1", "/").replace("~0", "~")
            val parent = contrat.modeles.getValue(ref.txt("model_id"))
            parent.champs().single { it.txt("name") == cle }.obj("type")
        }
    }

private fun verifierChamps(corps: JsonObject, noms: List<String>, exact: Boolean) {
    val champs = corps.champs().associateBy { it.txt("name") }
    require(noms.distinct().size == noms.size && (!exact || champs.keys == noms.toSet())) {
        "champs de défi incohérents"
    }
    noms.forEach {
        val champ = champs.getValue(it)
        val type = champ.obj("type")
        require(
            champ.bool("required") && !champ.bool("nullable") &&
                type.txt("kind") == "primitive" && type.txt("name") == "string"
        ) { "champ de défi textuel obligatoire requis : $it" }
    }
}

private fun literal(valeur: JsonPrimitive) = "Json.parseToJsonElement(${q(valeur.toString())})"
