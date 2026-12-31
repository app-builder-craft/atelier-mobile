package atelier.fabrication

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

internal class Session(private val contrats: List<Contrat>, doc: JsonObject) {
    val surAppareil = when (doc.option("stockage") ?: "memoire") {
        "memoire" -> false
        "appareil" -> true
        else -> error("stockage : memoire ou appareil attendu")
    }

    private val version = doc.txt("schema_version")
    private val complet = "storage" in doc || "protected_operations" in doc || version == "1.1.0"

    init {
        require(doc.txt("kind") == "session-protocol" && version in setOf("1.0.0", "1.1.0"))
        require(version == "1.1.0" == ("challenge" in doc)) { "challenge et version incompatibles" }
        if (complet) require(doc.txt("storage") == "tab")
    }

    private fun operation(ref: JsonObject): OperationSession {
        val contrat = ref.option("contract_id")?.let { id ->
            contrats.singleOrNull { it.id == id } ?: error("contrat de session inconnu : $id")
        } ?: contrats.single().also { require(!complet) { "contract_id requis" } }
        return OperationSession(contrat, contrat.operations.getValue(ref.txt("operation_id")))
    }

    private fun producteur(doc: JsonObject): Producteur {
        val op = operation(doc.obj("operation_ref"))
        val reponses = op.operation.liste("responses").filter {
            it.txt("outcome") == "success" && it.entier("status") in 200..299
        }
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
    private val protegees = mutableSetOf<OperationSession>()

    fun permetOperation(contrat: Contrat, operation: JsonObject): Boolean {
        val op = OperationSession(contrat, operation)
        return !complet || operation.obj("access").txt("mode") == "public" ||
            op in protegees || op == actualisation || op == signal
    }
    private fun ajouter(op: OperationSession, role: RoleSession) =
        require(roles.put(op, role) == null) { "rôles de session en collision : ${op.id}" }

    fun role(contrat: Contrat, id: String) =
        roles[OperationSession(contrat, contrat.operations.getValue(id))]

    private val producteur = producteur(doc.obj("producer"))
    val proprietaire = producteur.op.contrat
    private val projection = doc.obj("projection")
    private val menu = doc.obj("menu")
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
    val sujet = type(sujetRef)
    val serialiseur = "${proprietaire.paquet}.$sujet.serializer()"
    private val actualisation = proprietaire.operations.values.filter {
        "session_refresh" in it
    }.let {
        require(it.size <= 1) { "plusieurs opérations session_refresh sur le service de session" }
        it.singleOrNull()?.let { op -> OperationSession(proprietaire, op) }
    }
    private val reprise =
        doc["refresh"]?.jsonObject?.let(::producteur) ?: actualisation?.let { op ->
            val rep = op.operation.liste("responses").singleOrNull { it.entier("status") == 200 }
                ?: error("refresh : HTTP 200 doit être déclaré comme succès")
            val modele = rep.obj("body").txt("model_id")
            Producteur(op, 200, modele)
        }
    private val protocole = actualisation?.operation?.obj("session_refresh")
    val intervalle = protocole?.entier("poll_interval_seconds")?.also {
        require(
            protocole.keys.all { cle ->
                cle in setOf("poll_interval_seconds", "signal_operation_id")
            }
        )
        require(it in 1..Int.MAX_VALUE / 1_000) { "poll_interval_seconds : entier positif attendu" }
    }
    private val signal = protocole?.option("signal_operation_id")?.let { id ->
        val contrat = requireNotNull(actualisation).contrat
        OperationSession(
            contrat,
            contrat.operations[id] ?: error("signal_operation_id inconnu : $id")
        )
    }
    val adresseSignal = signal?.let { op ->
        "adresses.getValue(${q(op.contrat.identifiant)}) + ${q(op.operation.txt("path"))}"
    }

    fun estSignal(contrat: Contrat, id: String) =
        signal?.let { it.contrat === contrat && it.id == id } == true
    val repriseIndex = reprise?.let {
        "${it.op.contrat.proprietaireJvm} ${membre(it.op.id).trim('`')}"
    }
    val appelReprise = reprise?.let {
        val client = if (it.op.contrat.multiple) "${membre(it.op.contrat.identifiant)}." else ""
        "$client${membre(it.op.id)}()"
    }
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
            RoleSession(action = "ActionSession(ouverture = true)", reponse = { c, statut, brut ->
                if (defi != null) {
                    defi.decoder(c, statut, brut)
                } else if (statut == producteur.statut) {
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
        reprise?.let {
            verifierLecture(it.op)
            val operation = it.op.operation
            val reponses = operation.liste("responses")
            val conditionnelle = operation.parametresConditionnels()
            val succes = reponses.filter { rep ->
                rep.txt("outcome") == "success" && rep.entier("status") != 304
            }
            require(
                succes.singleOrNull()?.entier("status") == it.statut &&
                    (!conditionnelle || it.statut == 200)
            ) {
                "refresh : HTTP ${it.statut} doit être le seul succès avec une projection"
            }
            val media = succes.single().obj("body").txt("media_type")
            require(media == "application/json" || media.endsWith("+json")) {
                "refresh : succès JSON requis"
            }
            val sansCorps = reponses.any { rep -> rep.entier("status") == 304 && "body" !in rep }
            require(!conditionnelle || sansCorps) {
                "refresh : 304 sans corps requis si If-None-Match"
            }
            require(
                actualisation == null ||
                    (actualisation == it.op && it.statut == 200 && conditionnelle)
            ) {
                "session_refresh : liaison refresh, 200 JSON et If-None-Match requis"
            }
            val sujetRelu = verifierProjection(
                it.op.contrat,
                it.modele,
                actualisation = true,
                stagesRevises = conditionnelle
            )
            require(sujetCompatible(it.op.contrat, sujetRelu)) {
                "projection de refresh incompatible avec le sujet"
            }
            val action = "ActionSession(actualisation = true, conditionnelle = $conditionnelle)"
            ajouter(
                it.op,
                RoleSession(
                    actualisation = true,
                    conditionnelle = conditionnelle,
                    action = action,
                    reponse = {
                            contrat,
                            statut,
                            brut
                        ->
                        if (statut != it.statut) {
                            null
                        } else {
                            val projeter = projectionDepuis(contrat)
                            "rep.ouvrir($projeter(${requireNotNull(brut)}, rep.jetonEnvoye, " +
                                "fixerJeton = $conditionnelle))"
                        }
                    }
                )
            )
        }
        signal?.let {
            val jeton = verifierLecture(it, signal = true)
            require(jeton == verifierLecture(requireNotNull(actualisation))) {
                "signal : même schéma Bearer que la relecture requis"
            }
            val rep = it.operation.liste("responses").single { rep ->
                rep.txt("outcome") ==
                    "success"
            }
            val corps = rep.obj("body")
            require(
                it.opSansParametres() && rep.entier("status") == 200 &&
                    corps.txt("media_type") == "text/event-stream" &&
                    it.contrat.modeles.getValue(corps.txt("model_id")).let { modele ->
                        modele.txt("kind") == "scalar" && type(modele.obj("type")) == "String"
                    }
            ) { "signal : GET sans arguments et 200 text/event-stream de type chaîne requis" }
            ajouter(it, RoleSession())
        }
        defi?.installer()
    }

    private fun verifierLecture(op: OperationSession, signal: Boolean = false): String {
        op.exigerAcces("authenticated")
        val acces = op.operation.obj("access")
        val schemata = acces.textes("security_scheme_ids")
        val requete = op.operation.obj("request")
        require(
            schemata.size == 1 && acces.textes("permissions").isEmpty() &&
                op.contrat.securites.getValue(schemata.single()).txt("kind") == "bearer" &&
                op.operation.txt("method") == "GET" && cheminValide(op.operation.txt("path")) &&
                "body" !in requete &&
                (op.opSansParametres() || (!signal && op.operation.parametresConditionnels()))
        ) { "${op.id} : GET fixe, Bearer et sans arguments publics requis" }
        return schemata.single()
    }

    private fun OperationSession.opSansParametres() =
        operation.obj("request").liste("parameters").isEmpty()

    private fun verifierOperationsProtegees(entrees: List<JsonObject>) {
        entrees.forEach {
            val op = operation(it)
            val access = op.operation.obj("access")
            require(
                protegees.add(op) && it.txt("service_id") == op.contrat.service.txt("id") &&
                    it.txt("method") == op.operation.txt("method") &&
                    it.txt("path") == op.operation.txt("path") &&
                    access.txt("mode") != "public" &&
                    it.txt("security_scheme_id") in access.textes("security_scheme_ids")
            ) { "opération protégée incohérente : ${op.id}" }
        }
    }

    private fun verifierProjection(
        contrat: Contrat,
        modele: String,
        actualisation: Boolean = false,
        stagesRevises: Boolean = false
    ): JsonObject {
        fun ref(
            racine: String,
            doc: JsonObject,
            cle: String,
            indispensable: Boolean = actualisation
        ) = champ(contrat, racine, doc.pointeur(cle), indispensable)
        fun type(racine: String, doc: JsonObject, cle: String, type: String) =
            require(atelier.fabrication.type(ref(racine, doc, cle)) == type) {
                "${doc.pointeur(cle)} : le service doit déclarer un $type sans élément nul"
            }
        if (!actualisation) type(modele, projection, "token_pointer", "String")
        if (stagesRevises) {
            val jetonDansProjection =
                runCatching { ref(modele, projection, "token_pointer", false) }
            require(jetonDansProjection.isFailure) {
                "refresh : la projection ne doit pas déclarer le jeton"
            }
        }
        type(modele, projection, "allowed_paths_pointer", "List<String>")
        if ("permissions_pointer" in projection) {
            type(modele, projection, "permissions_pointer", "List<String>")
        }
        fun modeleEntree(liste: JsonObject, pointeur: String): String {
            require(
                liste.txt("kind") == "array" && liste.obj("items").txt("kind") == "model" &&
                    (!actualisation || "items_nullable" !in liste)
            ) { "$pointeur : le service doit déclarer une liste d’objets sans élément nul" }
            return liste.obj("items").txt("model_id")
        }
        val liste = ref(modele, projection, "menu_pointer")
        val vus = mutableSetOf<String>()
        fun verifierEntree(item: String, premierNiveau: Boolean) {
            if (!vus.add(item)) return
            type(item, menu, "label_pointer", "String")
            type(item, menu, "path_pointer", "String")
            if ("actions_pointer" in menu) type(item, menu, "actions_pointer", "List<String>")
            if ("children_pointer" in menu) {
                val enfants = if (premierNiveau) {
                    ref(item, menu, "children_pointer", false)
                } else {
                    runCatching { ref(item, menu, "children_pointer", false) }.getOrNull() ?: return
                }
                val enfant = modeleEntree(enfants, menu.pointeur("children_pointer"))
                if (actualisation) verifierEntree(enfant, false)
            }
        }
        verifierEntree(modeleEntree(liste, projection.pointeur("menu_pointer")), true)
        // Un service sans relecture vivante garde ses règles d’avant.
        etapes.takeUnless { actualisation && !stagesRevises }.orEmpty().forEach {
            val estNul = it.predicat.txt("operator") == "is-null"
            val champ = champ(
                contrat,
                modele,
                it.predicat.pointeur("pointer"),
                indispensable = protocole != null,
                nullableFinal = estNul
            )
            if (!estNul) require(type(champ) == "Boolean")
        }
        return ref(modele, projection, "subject_pointer")
    }

    private fun sujetCompatible(contrat: Contrat, ref: JsonObject): Boolean {
        if (ref == sujetRef) return true
        if (contrat !== proprietaire || ref.txt("kind") != "model") return false
        // Deux réponses peuvent déclarer le même objet en ligne sous des identifiants distincts.
        fun forme(modele: JsonObject) = modele.champs().associate { champ ->
            champ.txt("name") to champ.filterKeys { it in setOf("required", "nullable", "type") }
        }
        val modeles = listOf(sujetRef, ref).map { contrat.modeles.getValue(it.txt("model_id")) }
        return modeles.all { modele ->
            modele.txt("kind") == "object" && modele["additional_properties"] !is JsonObject &&
                modele.liste("evidence").none {
                    val preuve = it.txt("locator")
                    "/oneOf/" in preuve || "/anyOf/" in preuve || "/allOf/" in preuve
                }
        } && forme(modeles.first()) == forme(modeles.last())
    }

    fun projette(droits: List<String>) = droits.all { droit ->
        if ('#' in droit && "actions_pointer" in menu) {
            val chemin = droit.substringBefore('#')
            val action = droit.substringAfter('#')
            val route =
                chemin == "/" || chemin.matches(Regex("/(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_-]+"))
            route && action.isNotEmpty() && action.none {
                it.isWhitespace() || it.isISOControl() || it == '#'
            }
        } else {
            "permissions_pointer" in projection
        }
    }

    fun source(): String {
        proprietaire.utiliser(sujetRef.txt("model_id"))
        fun JsonObject.cle(nom: String) = option(nom)?.let { q(pointeur(nom)) } ?: "null"
        val stages = etapes.joinToString(", ") {
            val attendu = if (it.predicat.txt("operator") ==
                "is-null"
            ) {
                "JsonNull"
            } else {
                "JsonPrimitive(true)"
            }
            "Triple(${q(it.id)}, ${it.predicat.cle("pointer")}, $attendu)"
        }
        return """
            |internal fun projeter(valeur: JsonElement, jetonEnvoye: String? = null, fixerJeton: Boolean = false): Connexion<$sujet, Droit> = projeterSession(
            |    valeur, ${proprietaire.serialiseur(
            sujetRef
        )}, ${projection.cle("subject_pointer")},
            |    ${projection.cle("token_pointer")}, ${projection.cle("allowed_paths_pointer")},
            |    ${projection.cle("menu_pointer")}, ${projection.cle("permissions_pointer")},
            |    ${menu.cle(
            "label_pointer"
        )}, ${menu.cle("path_pointer")}, ${menu.cle("actions_pointer")},
            |    ${menu.cle(
            "children_pointer"
        )}, Droit.entries, Droit::code, listOf($stages), jetonEnvoye, fixerJeton,
            |)
        """.trimMargin()
    }

    private fun projectionDepuis(contrat: Contrat) =
        if (contrat === proprietaire) "projeter" else "${proprietaire.paquet}.projeter"

    private fun etape(doc: JsonObject): Etape {
        val id = doc.txt("id")
        val predicat = doc.obj("predicate").also {
            it.pointeur("pointer")
            require(it.txt("operator") in setOf("is-null", "is-true"))
        }
        val fin = doc.obj("completion")

        val resultat = producteur(fin.obj("producer"))
        require(
            resultat.op.operation.obj("access").txt("mode") in setOf("authenticated", "authorized")
        )
        val effet = fin.txt("effect")
        require(effet in setOf("acknowledge", "clear-and-reconnect"))
        val condition = fin["result_condition"]?.jsonObject?.let {
            val pointeur = it.pointeur("pointer")
            require(
                type(champ(resultat.op.contrat, resultat.modele, pointeur)) ==
                    "Boolean"
            )
            pointeur to it.bool("equals")
        }
        return Etape(id, predicat, resultat, effet == "clear-and-reconnect", condition)
    }

    private inner class DefinirDefi(private val doc: JsonObject) {
        init {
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
                    require(statut != producteur.statut)
                }

                "members" -> {
                    champ(proprietaire, modeleDefi, selection.pointeur("challenge_pointer"))
                    champ(proprietaire, session, selection.pointeur("session_pointer"))
                    require(selection.txt("challenge_pointer") != selection.txt("session_pointer"))
                }

                "literal" -> {
                    champ(proprietaire, modeleDefi, selection.pointeur("pointer"))
                    champ(proprietaire, session, selection.pointeur("pointer"))
                    require(
                        selection.getValue("challenge_value") != selection.getValue("session_value")
                    )
                }

                else -> error("mode de défi inconnu")
            }
            when (origine.txt("source")) {
                "username" -> Unit

                "response" -> {
                    require(
                        type(
                            champ(proprietaire, modeleDefi, origine.pointeur("pointer"))
                        ) ==
                            "String"
                    )
                }

                else -> error("origine du défi inconnue")
            }
            if ("lifetime_seconds_pointer" in doc) {
                require(
                    type(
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
            return "run { val valeur = $b; if ($choix) { rep.attendre($reference, $duree) " +
                "} else rep.ouvrir(${projectionDepuis(contrat)}(valeur)) }"
        }

        fun installer() {
            ajouterDefi(verification, verificationDoc, verificationDoc.txt("code_field"))
            renvoi?.let {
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
            val saisie = code?.let {
                ", ${q(it)} to code, ${liaison.entier("length")}, ${liaison.bool("numeric")}"
            }.orEmpty()
            val charge = "corpsDefi(${q(ref)}, requireNotNull(reference)$saisie)"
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
    val actualisation: Boolean = false,
    val conditionnelle: Boolean = false,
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

private fun champ(
    contrat: Contrat,
    modele: String,
    pointeur: String,
    indispensable: Boolean = false,
    nullableFinal: Boolean = false
): JsonObject = contexte("pointeur $pointeur dans $modele") {
    val racine = JsonObject(
        mapOf(
            "kind" to JsonPrimitive("model"),
            "model_id" to JsonPrimitive(modele)
        )
    )
    if (pointeur.isEmpty()) return@contexte racine
    val segments = pointeur.drop(1).split('/')
    segments.foldIndexed(racine) { index, ref, segment ->
        val cle = segment.replace("~1", "/").replace("~0", "~")
        val parent = contrat.modeles.getValue(ref.txt("model_id"))
        val champ = parent.champs().singleOrNull { it.txt("name") == cle }
            ?: error("le service doit déclarer le champ $cle")
        if (indispensable) {
            val accepteNull = nullableFinal && index == segments.lastIndex
            require(champ.bool("required") && (accepteNull || !champ.bool("nullable"))) {
                "le service doit déclarer le champ $cle obligatoire" +
                    if (accepteNull) "" else " et non nullable"
            }
        }
        champ.obj("type")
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

internal fun JsonObject.parametresConditionnels() =
    obj("request").liste("parameters").singleOrNull()?.let {
        it.txt("in") == "header" && it.txt("name").equals("If-None-Match", ignoreCase = true) &&
            !it.bool("required") && type(it.obj("type")) == "String"
    } == true
