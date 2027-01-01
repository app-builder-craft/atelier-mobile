package atelier.fabrication

import java.io.File
import kotlinx.serialization.json.JsonObject

private const val MEDIA_PAGE = "application/a2ui+json"
private const val MEDIA_DIVKIT = "application/json"

internal class Pages(
    val contrat: Contrat,
    lire: String,
    agir: String,
    private val divkit: Boolean
) {
    val operations = setOf(lire, agir)
    private val lecture = operation(lire, "GET", "")
    private val ecriture = operation(agir, "POST", "/actions")

    val source = """

        @get:JvmSynthetic
        override val pagesAtelier = PagesAtelier(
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
        require(("bodies" in succes) != ("body" in succes)) {
            "$id : une déclaration de corps HTTP 200 attendue"
        }
        val corps = if ("bodies" in succes) succes.liste("bodies") else listOf(succes.obj("body"))
        val medias = corps.map { it.txt("media_type") }
        require(
            succes.entier("status") == 200 && MEDIA_PAGE in medias &&
                medias.distinct().size == medias.size && (!divkit || MEDIA_DIVKIT in medias)
        ) { "$id : HTTP 200 doit déclarer A2UI et, avec pagesDivkit, DivKit" }
        val formes = mapOf(MEDIA_PAGE to "array", MEDIA_DIVKIT to "object")
        for (body in corps) {
            val forme = formes[body.txt("media_type")]
            require(
                forme != null && body.obj("envelope").txt("kind") == "none" &&
                    contrat.modeles.getValue(body.txt("model_id")).txt("kind") == forme
            ) { "$id : tableau $MEDIA_PAGE ou objet $MEDIA_DIVKIT sans enveloppe attendu" }
        }
        val index = "${contrat.identifiant}:$id"
        val liseurs = if (divkit) listOf(MEDIA_PAGE, MEDIA_DIVKIT) else listOf(MEDIA_PAGE)
        for ((position, media) in liseurs.withIndex()) {
            val body = corps.single { it.txt("media_type") == media }
            val variante = JsonObject((succes - "bodies") + ("body" to body))
            contrat.reponsesEssai +=
                contrat.reponseEssai(membre(id), index, variante, position, liseurs.size, true)
        }
        val arguments = listOf(
            q(index),
            q(verbe),
            q(suffixe),
            "$dansChemin",
            mediaEnvoi?.let(::q) ?: "null",
            "setOf(${liseurs.joinToString(transform = ::q)})"
        )
        return "OperationPage(${arguments.joinToString()})"
    }
}

internal fun configurerPages(
    texte: String,
    fichiers: List<File>,
    clients: List<Contrat>,
    session: Session?,
    divkit: Boolean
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
    return Pages(contrat, lire, agir, divkit)
}
