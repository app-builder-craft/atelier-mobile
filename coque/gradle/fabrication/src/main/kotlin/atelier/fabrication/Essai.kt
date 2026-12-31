package atelier.fabrication

import kotlinx.serialization.json.JsonObject

internal fun Contrat.essai(): String =
    """
        |package atelier.mobile.essai
        |
        |import atelier.mobile.moteur.*
        |import kotlinx.datetime.LocalDate
        |import kotlin.time.Instant
        |import kotlinx.serialization.builtins.*
        |import kotlinx.serialization.json.Json as JsonEssai
        |import kotlinx.serialization.json.buildJsonObject
        |import kotlinx.serialization.json.put
        |
        |val ServiceFactice.${membre(identifiant)} get() = ${nom(identifiant)}Factice(this)
        |
        |class ${nom(
        identifiant
    )}Factice internal constructor(private val transport: ServiceFactice) {
        |    ${reponsesEssai.joinToString("\n\n").prependIndent("    ").trimStart()}
        |}
        |
    """.trimMargin()

internal fun Contrat.reponseEssai(
    fonction: String,
    cle: String,
    reponse: JsonObject,
    index: Int,
    nombre: Int,
    pageBrute: Boolean = false
): String {
    val statut = reponse.entier("status")
    val suffixe = if (nombre == 1) "" else "Http${statut}_${index + 1}"
    val nom = fonction.trim('`') + suffixe
    val corps = reponse["body"] as? JsonObject
    val media = corps?.txt("media_type")
    val enveloppe = corps?.obj("envelope")
    val champ = enveloppe?.takeUnless { it.txt("kind") == "none" }?.txt("data_field")
    val (parametre, contenu) = when {
        corps == null -> "" to "byteArrayOf()"

        pageBrute -> "document: String" to "document.encodeToByteArray()"

        media!!.estJson() -> {
            val id = corps.txt("model_id")
            val type = runCatching { "$paquet.${utiliser(id)}" }.getOrElse {
                if (it !is NonPrisEnCharge) throw it
                "ValeurJson"
            }
            val brut = if (type == "ValeurJson") {
                "JsonEssai.parseToJsonElement(valeur.serialiser())"
            } else {
                "JsonEssai.encodeToJsonElement(${serialiseurModele(
                    modeles.getValue(id),
                    ecrire = true
                )}, valeur)"
            }
            val json = if (champ == null) brut else "buildJsonObject { put(${q(champ)}, $brut) }"
            "valeur: $type" to "$json.toString().encodeToByteArray()"
        }

        else -> "valeur: Fichier" to "valeur.octets"
    }
    val arguments = listOf(parametre, "attendre: Long = 0")
        .filter(String::isNotEmpty).joinToString(", ")
    return """
        |fun ${membre(nom)}($arguments) {
        |    transport.repondre(${q(cle)}, ReponseFactice.Http(
        |        $statut, ${media?.let(::q) ?: "null"}, $contenu
        |    ), attendre)
        |}
        |
        |fun ${membre(nom)}(reponse: ReponseFactice, attendre: Long = 0) {
        |    transport.repondre(${q(cle)}, reponse, attendre)
        |}
    """.trimMargin()
}
