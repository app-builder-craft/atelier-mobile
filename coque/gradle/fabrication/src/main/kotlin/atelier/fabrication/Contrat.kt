package atelier.fabrication

import java.net.URI
import java.text.Normalizer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal fun <T> contexte(nom: String, action: () -> T): T = try {
    action()
} catch (e: Exception) {
    throw IllegalArgumentException("$nom : ${e.message}", e)
}

internal fun JsonObject.obj(cle: String) = getValue(cle).jsonObject
internal fun JsonObject.txt(cle: String) = getValue(cle).jsonPrimitive.let {
    require(it.isString) { "$cle doit être du texte" }
    it.content
}
internal fun JsonObject.bool(cle: String) = getValue(cle).jsonPrimitive.boolean
internal fun JsonObject.entier(cle: String) = getValue(cle).jsonPrimitive.int
internal fun JsonObject.liste(cle: String) = getValue(cle).jsonArray.map { it.jsonObject }
internal fun JsonObject.textes(cle: String) =
    getValue(cle).jsonArray.map { it.jsonPrimitive.content }
internal fun JsonObject.champs() = liste("fields")
internal fun JsonObject.cles(vararg cles: String) = require((keys - cles.toSet()).isEmpty()) {
    "propriétés non prises en charge : ${keys - cles.toSet()}"
}

internal fun q(texte: String) = JsonPrimitive(texte).toString().replace("$", "\\$")
internal fun nom(texte: String) =
    texte.split('-', '.', '_').joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }.also {
        require(it.matches(Regex("[A-Za-z][A-Za-z0-9]*"))) { "nom Kotlin impossible : $texte" }
    }
internal fun membre(texte: String): String {
    require(
        texte.matches(Regex("[A-Za-z_][A-Za-z_0-9-]*")) &&
            texte !in setOf("_", "toString", "hashCode", "equals")
    ) {
        "nom Kotlin impossible : $texte"
    }
    return "`$texte`"
}
internal fun enumNom(texte: String) =
    Normalizer.normalize(texte.substringAfterLast(':'), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}"), "").uppercase().replace(Regex("[^A-Z0-9]+"), "_").trim('_').let {
            require(it.matches(Regex("[A-Z][A-Z0-9_]*"))) { "constante Kotlin impossible : $texte" }
            it
        }

internal class Contrat(val doc: JsonObject, protocole: JsonObject?, avertir: (String) -> Unit) {
    val service = contexte("contrat.json") {
        require(
            doc.txt("kind") == "backend-contract" &&
                doc.txt("schema_version") in setOf("1.0.0", "1.1.0", "1.2.0")
        ) {
            "version du contrat non prise en charge"
        }
        doc.cles(
            "kind",
            "schema_version",
            "contract",
            "sources",
            "services",
            "security_schemes",
            "operations",
            "models"
        )
        doc.liste("services").single()
    }
    val base = contexte("adresse du service ${service.txt("id")}") {
        require("runtime_binding" !in service) { "adresse dynamique non prise en charge" }
        val url = URI(service.liste("base_urls").single().txt("url"))
        require(
            url.scheme == "https" && url.host != null && url.rawUserInfo == null &&
                url.rawQuery == null && url.rawFragment == null &&
                cheminValide(url.rawPath.ifEmpty { "/" })
        ) {
            "une seule adresse HTTPS canonique est requise"
        }
        url.toASCIIString().trimEnd('/')
    }
    val operations = indexer(doc.liste("operations"))
    val modeles = indexer(doc.liste("models"))
    val securites = indexer(doc.liste("security_schemes"))
    val droits = operations.values.flatMap {
        it.obj("access").textes("permissions")
    }.distinct().associateWith { droit ->
        contexte("droit $droit") {
            val morceaux = droit.split('#')
            require(morceaux.size <= 2 && (morceaux.size == 1 || cheminValide(morceaux.first())))
            enumNom(morceaux.last())
        }
    }.also { require(it.values.distinct().size == it.size) { "collision des droits : $it" } }
    val session = protocole?.let { contexte("session.json") { Session(this, it) } }
    val motifs = linkedMapOf<String, String>()
    val lireMotifs = linkedMapOf<String, String>()

    init {
        service.liste("evidence").map {
            it.txt("locator")
        }.filter { it.startsWith("x-atelier-reading ") }.forEach {
            val lecture = Json.parseToJsonElement(it.substringAfter(' ')).jsonObject
            val exclus = lecture.obj("operations").entier("excluded")
            val details = lecture["excluded"]?.let { lecture.liste("excluded") }.orEmpty()
            details.forEach { detail ->
                avertir("Opération exclue : ${detail.txt("operation")} — ${detail.txt("reason")}")
            }
            require(exclus == details.size) {
                "$exclus opérations exclues. Réexporter le contrat avec includeExclusions pour obtenir chaque nom et sa raison."
            }
        }
        val noms = modeles.keys.map(::nom)
        require(
            noms.distinct().size == noms.size && noms.none {
                it in nomsReserves
            }
        ) { "collision des modèles : $noms" }
    }

    fun rendre(): String {
        val fonctions = operations.values.joinToString("\n\n") {
            contexte("opération ${it.txt("id")}") { operation(it) }
        }
        val classes = modeles.values.joinToString("\n\n") {
            contexte("modèle ${it.txt("id")}") { modele(it) }
        }
        val projection = session?.source.orEmpty()
        val sujet = session?.sujet ?: "Nothing"
        return """
            |package atelier.mobile.moteur
            |
            |import io.ktor.client.engine.HttpClientEngine
            |import kotlinx.coroutines.flow.StateFlow
            |import kotlinx.datetime.LocalDate
            |import kotlinx.serialization.json.*
            |import kotlin.time.Instant
            |
            |enum class Droit(internal val code: String) {
            |    ${droits.entries.joinToString(", ") { "${it.value}(${q(it.key)})" }};
            |}
            |
            |sealed interface Motif {
            |    ${motifs.entries.joinToString("\n    ") { "data object ${it.value} : Motif" }}
            |    data object SansMotif : Motif
            |    class Code internal constructor(val code: String) : Motif {
            |        override fun toString() = "Motif.Code"
            |    }
            |}
            |
            |class Service private constructor(moteur: HttpClientEngine) {
            |    internal companion object {
            |        @JvmSynthetic
            |        fun creer(moteur: HttpClientEngine) = Service(moteur)
            |    }
            |
            |    private val fil = Fil<$sujet, Droit>(moteur, ${q(base)})
            |    val session: StateFlow<SessionActive<$sujet, Droit>?> = fil.session
            |    fun peut(droit: Droit): Boolean = fil.peut(droit)
            |    @JvmSynthetic
            |    internal fun fermerTransport() = fil.fermer()
            |
            |${fonctions.prependIndent("    ")}
            |}
            |
            |$classes
            |
            |$projection
            |${lireMotifs.values.joinToString("\n\n")}
            |
        """.trimMargin()
    }

    companion object {
        private val nomsReserves = setOf(
            "Service", "Droit", "Motif", "ResultatAppel", "Champ", "Fil", "SessionActive", "Menu",
            "String", "Int", "Long", "Double", "Boolean", "Unit", "List", "Set",
            "ByteArray", "Nothing", "Instant", "LocalDate"
        )
    }
}

internal fun cheminValide(chemin: String) =
    chemin.startsWith('/') && chemin.split('/').drop(1).dropLastWhile { it.isEmpty() }.all {
        it.matches(Regex("[A-Za-z0-9._~-]+")) && it !in setOf(".", "..")
    } && "//" !in chemin

private fun indexer(liste: List<JsonObject>) = liste.associateBy { it.txt("id") }.also {
    require(it.size == liste.size) { "identifiants dupliqués" }
}
