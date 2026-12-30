package atelier.fabrication

import kotlinx.serialization.json.JsonObject

internal class Session(private val contrat: Contrat, doc: JsonObject) {
    init {
        doc.cles(
            "schema_version",
            "kind",
            "producer",
            "logout_operation_ref",
            "projection",
            "menu",
            "stages"
        )
        require(doc.txt("kind") == "session-protocol" && doc.txt("schema_version") == "1.0.0") {
            "version non prise en charge"
        }
        require("stages" !in doc || doc.liste("stages").isEmpty()) {
            "stages : étapes supplémentaires non prises en charge"
        }
    }

    private fun operation(ref: JsonObject): JsonObject {
        ref.cles("operation_id")
        return contrat.operations.getValue(ref.txt("operation_id"))
    }

    private val producteur = doc.obj("producer").let {
        it.cles("operation_ref")
        operation(it.obj("operation_ref"))
    }
    private val sortie = operation(doc.obj("logout_operation_ref"))
    val ouvrir = producteur.txt("id")
    val fermer = sortie.txt("id")
    val modele = producteur.liste("responses").single {
        it.txt("outcome") == "success"
    }.obj("body").txt("model_id")

    init {
        require(producteur.obj("access").txt("mode") == "public") {
            "producer : opération publique requise"
        }
        require(sortie.obj("access").txt("mode") == "authenticated") {
            "logout_operation_ref : opération authentifiée sans droit requis"
        }
        require("body" !in sortie.liste("responses").single { it.txt("outcome") == "success" }) {
            "logout_operation_ref : réponse de succès vide requise"
        }
    }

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
        it.cles("label_pointer", "path_pointer", "actions_pointer")
    }
    private val jeton = projection("token_pointer", "String")
    private val chemins = projection("allowed_paths_pointer", "List<String>")
    private val sujetLu = pointeur(modele, projection.txt("subject_pointer"), "valeur")
    val sujet = contrat.type(sujetLu.second)
    private val menuLu = pointeur(modele, projection.txt("menu_pointer"), "valeur")
    private val permissions = if ("permissions_pointer" in
        projection
    ) {
        projection("permissions_pointer", "List<String>")
    } else {
        "emptyList<String>()"
    }

    private fun projection(cle: String, type: String) =
        pointeur(modele, projection.txt(cle), "valeur", type).first

    val source: String
        get() {
            require(
                contrat.modeles.getValue(sujetLu.second.txt("model_id")).txt("kind") == "object" &&
                    sujet != nom(modele)
            ) {
                "subject_pointer : objet distinct attendu"
            }
            require(menuLu.second.txt("kind") == "array" && "items_nullable" !in menuLu.second) {
                "menu_pointer : liste attendue"
            }
            val item = menuLu.second.obj("items").txt("model_id")
            fun lire(cle: String, type: String) = pointeur(item, menu.txt(cle), "item", type).first
            val titre = lire("label_pointer", "String")
            val chemin = lire("path_pointer", "String")
            val actions = if ("actions_pointer" in
                menu
            ) {
                lire("actions_pointer", "List<String>")
            } else {
                "emptyList()"
            }
            val droitsMenu = "actions_pointer" in menu
            require(
                contrat.droits.keys.none {
                    it.contains('#') && !droitsMenu &&
                        "permissions_pointer" !in projection
                }
            ) {
                "droits sans projection : ${contrat.droits.keys}"
            }
            require(
                contrat.droits.keys.none {
                    !it.contains('#') &&
                        "permissions_pointer" !in projection
                }
            ) {
                "droits plats sans permissions_pointer : ${contrat.droits.keys}"
            }
            return """
                |private fun projeter(valeur: ${nom(modele)}): Connexion<$sujet, Droit> {
                |    val chemins = $chemins.toSet()
                |    val menu = ${menuLu.first}.map { item -> Menu($titre, $chemin, $actions) }.filter { it.chemin in chemins && cheminMenu(it.chemin) }
                |    val permissions = $permissions
                |    val codes = ${if (droitsMenu) {
                """permissions.filterNot { it.startsWith('/') && '#' in it } +
                    |        menu.flatMap { item -> item.actions.filter(::actionMenu).map { item.chemin + "#" + it } }"""
            } else {
                "permissions"
            }}
                |    val droits = Droit.entries.filter { it.code in codes }.toSet()
                |    return Connexion($jeton, SessionActive(${sujetLu.first}, menu, droits))
                |}
            """.trimMargin()
        }

    private fun pointeur(
        id: String,
        chemin: String,
        racine: String,
        type: String? = null
    ): Pair<String, JsonObject> = contexte("pointeur $chemin") {
        require(chemin.startsWith('/') && !Regex("~(?![01])").containsMatchIn(chemin)) {
            "pointeur de champ requis"
        }
        var ref = contrat.modeles.getValue(id)
        val acces = chemin.drop(1).split('/').mapIndexed { index, segment ->
            val cle = segment.replace("~1", "/").replace("~0", "~")
            val objet = if (index == 0) ref else contrat.modeles.getValue(ref.txt("model_id"))
            val champ = objet.champs().single { it.txt("name") == cle }
            require(champ.bool("required") && !champ.bool("nullable")) {
                "champ obligatoire non nullable attendu : $cle"
            }
            ref = champ.obj("type")
            membre(cle)
        }
        if (type != null) require(contrat.type(ref) == type) { "type $type attendu" }
        "$racine.${acces.joinToString(".")}" to ref
    }
}
