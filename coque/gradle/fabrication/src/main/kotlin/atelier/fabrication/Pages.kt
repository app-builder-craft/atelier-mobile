package atelier.fabrication

import java.io.File

private const val MEDIA_PAGE = "application/a2ui+json"

internal class Pages(val contrat: Contrat, lire: String, agir: String) {
    val operations = setOf(lire, agir)
    private val lecture = operation(lire, "GET", "")
    private val ecriture = operation(agir, "POST", "/actions")

    val source = """

        @get:JvmSynthetic
        val pagesAtelier = PagesAtelier(
            fil,
            adresses.getValue(${q(contrat.identifiant)}),
            $lecture,
            $ecriture,
            ::reprendreSession
        )
    """.trimEnd()

    private fun operation(id: String, verbe: String, suffixe: String): String {
        val op = contrat.operations.getValue(id)
        val acces = op.obj("access")
        val session = requireNotNull(contrat.session)
        require(
            session.role(contrat, id) == null && !session.estSignal(contrat, id) &&
                session.permetOperation(contrat, op) && acces.txt("mode") != "public" &&
                acces.textes("permissions").isEmpty() &&
                contrat.securites.getValue(acces.textes("security_scheme_ids").single())
                    .txt("kind") == "bearer"
        ) { "$id : opération de page sous Bearer, autorisée à toute session complète" }

        val chemin = op.txt("path")
        val requete = op.obj("request")
        val parametre = requete.liste("parameters").single()
        val typeParametre = contrat.dereferencer(parametre.obj("type"))
        val dansChemin = parametre.txt("in") == "path"
        val cle = parametre.txt("name")
        require(
            op.txt("method") == verbe && parametre.bool("required") &&
                typeParametre.option(
                    "name"
                ) == "string" && typeParametre.txt("kind") == "primitive" &&
                if (dansChemin) {
                    cle.matches(Regex("[A-Za-z_][A-Za-z_0-9.-]*")) &&
                        chemin == "/pages/{$cle}$suffixe"
                } else {
                    chemin == "/pages$suffixe" && parametre.txt("in") == "query" && cle == "chemin"
                }
        ) { "$id : $verbe /pages/{page}$suffixe ou /pages$suffixe?chemin=…" }

        val mediaEnvoi = if (verbe == "GET") {
            require("body" !in requete) { "$id : un GET de page est sans corps" }
            null
        } else {
            val corps = requete.obj("body")
            val media = corps.textes("media_types").single()
            require(
                corps.bool("required") && media in setOf(MEDIA_PAGE, "application/json") &&
                    contrat.modeles.getValue(corps.txt("model_id")).txt("kind") == "object"
            ) { "$id : corps du geste A2UI officiel" }
            val refus = op.liste("responses").single { it.entier("status") == 422 }
            require(refus.obj("body").txt("media_type") == "application/problem+json") {
                "$id : HTTP 422 doit déclarer application/problem+json"
            }
            media
        }

        val succes = op.liste("responses").single { it.txt("outcome") == "success" }
        val corps = succes.obj("body")
        require(
            succes.entier("status") == 200 && corps.txt("media_type") == MEDIA_PAGE &&
                corps.obj("envelope").txt("kind") == "none" &&
                contrat.modeles.getValue(corps.txt("model_id")).txt("kind") == "array"
        ) { "$id : HTTP 200 doit contenir un tableau $MEDIA_PAGE sans enveloppe" }

        val index = "${contrat.identifiant}:$id"
        contrat.reponsesEssai += contrat.reponseEssai(membre(id), index, succes, 0, 1, true)
        val arguments = listOf(
            q(index),
            q(verbe),
            q(suffixe),
            "$dansChemin",
            mediaEnvoi?.let(::q) ?: "null"
        )
        return "OperationPage(${arguments.joinToString()})"
    }
}

internal fun configurerPages(
    texte: String,
    fichiers: List<File>,
    clients: List<Contrat>,
    session: Session?
): Pages {
    val options = texte.split(',')
    require(options.size == 3 && options.all { it.isNotBlank() } && options[1] != options[2]) {
        "pagesA2ui=service,operation-lecture,operation-geste"
    }
    val (service, lire, agir) = options
    val contrat = fichiers.zip(clients).singleOrNull { (fichier, _) ->
        fichier.nameWithoutExtension == service
    }?.second
    require(contrat != null && session?.appelReprise != null) {
        "pagesA2ui : contrat nommé et relecture de session requis"
    }
    require(clients.none { it.multiple && it.identifiant == "pagesAtelier" }) {
        "pagesA2ui : pagesAtelier est un nom réservé au lecteur"
    }
    return Pages(contrat, lire, agir)
}
