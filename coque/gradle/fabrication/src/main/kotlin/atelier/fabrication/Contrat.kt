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
    if (e is NonPrisEnCharge) throw NonPrisEnCharge("$nom : ${e.message}")
    throw IllegalArgumentException("$nom : ${e.message}", e)
}

internal fun JsonObject.obj(cle: String) = getValue(cle).jsonObject
internal fun JsonObject.txt(cle: String) = getValue(cle).jsonPrimitive.let {
    require(it.isString) { "$cle doit être du texte" }
    it.content
}
internal fun JsonObject.bool(cle: String) = getValue(cle).jsonPrimitive.let {
    require(!it.isString) { "$cle doit être un booléen" }
    it.boolean
}
internal fun JsonObject.entier(cle: String) = getValue(cle).jsonPrimitive.let {
    require(!it.isString) { "$cle doit être un entier" }
    it.int
}
internal fun JsonObject.liste(cle: String) = getValue(cle).jsonArray.map { it.jsonObject }
internal fun JsonObject.textes(cle: String) = getValue(cle).jsonArray.map {
    require(it.jsonPrimitive.isString) { "$cle doit contenir du texte" }
    it.jsonPrimitive.content
}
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
        texte.matches(Regex("[A-Za-z_][A-Za-z_0-9.-]*")) &&
            texte !in setOf("_", "toString", "hashCode", "equals")
    ) {
        "nom Kotlin impossible : $texte"
    }
    return "`${texte.replace('.', '_')}`"
}
internal fun enumNom(texte: String) =
    Normalizer.normalize(texte.substringAfterLast(':'), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}"), "").uppercase().replace(Regex("[^A-Z0-9]+"), "_").trim('_').let {
            require(it.matches(Regex("[A-Z][A-Z0-9_]*"))) { "constante Kotlin impossible : $texte" }
            it
        }

internal class NonPrisEnCharge(raison: String) : IllegalArgumentException(raison)

internal fun accepte(condition: Boolean, raison: () -> String) {
    if (!condition) throw NonPrisEnCharge(raison())
}

internal class Contrat(
    val doc: JsonObject,
    val identifiant: String,
    val multiple: Boolean,
    private val avertir: (String) -> Unit
) {
    val paquet = "atelier.mobile.moteur" + if (multiple) ".`$identifiant`" else ""
    val id = doc.obj("contract").txt("id")
    var session: Session? = null
    lateinit var droits: Map<String, String>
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
    val droitsDeclares = operations.values.flatMap {
        it.obj("access").textes("permissions")
    }.distinct()
    val motifs = linkedMapOf<String, String>()
    val lireMotifs = linkedMapOf<String, String>()

    init {
        verifier()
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
        val fonctions = operations.keys.groupBy(::membre).values.filter { it.size > 1 }
        require(fonctions.isEmpty()) { "collision des opérations : $fonctions" }
        val noms = modeles.keys.map(::nom)
        require(
            noms.distinct().size == noms.size && noms.none {
                it in nomsReserves
            }
        ) { "collision des modèles : $noms" }
    }

    private val sourcesModeles = mutableMapOf<String, String>()
    private val utilises = linkedSetOf<String>()

    fun utiliser(id: String, json: Boolean = true): String {
        val vus = linkedSetOf<String>()
        fun visiter(cle: String) {
            if (!vus.add(cle)) return
            val objet = modeles.getValue(cle)
            accepte(!json || !objet.contientFichierDirect()) {
                "modèle binaire employé hors multipart : $cle"
            }
            sourceModele(cle)
            dependances(objet).forEach(::visiter)
        }
        visiter(id)
        utilises.addAll(vus)
        return nom(id)
    }

    private fun sourceModele(id: String) = sourcesModeles.getOrPut(id) {
        contexte("modèle $id") { modele(modeles.getValue(id)) }
    }

    fun rendre(): String {
        val fonctions = operations.values.mapNotNull { op ->
            val id = op.txt("id")
            try {
                contexte("opération $id") { operation(op) }
            } catch (e: NonPrisEnCharge) {
                require(
                    op.obj("access").textes("permissions").isEmpty() &&
                        session?.role(this, id) == null
                ) {
                    "opération indispensable : ${e.message}"
                }
                avertir("Opération écartée : ${e.message}")
                null
            }
        }
        val projection = session?.takeIf { it.proprietaire === this }?.source().orEmpty()
        val classes = utilises.map(::sourceModele)
        avertir("Moteur $identifiant : ${fonctions.size}/${operations.size} opérations fabriquées")
        val sujet = session?.sujet ?: "Nothing"
        val proprietaire = session?.proprietaire
        val sujetQualifie = if (proprietaire != null && proprietaire !== this) {
            "${proprietaire.paquet}.$sujet"
        } else {
            sujet
        }
        val constructeur = if (multiple) {
            "class Client internal constructor(private val fil: Fil<$sujetQualifie, Droit>) {"
        } else {
            """
                |class Service private constructor(moteur: HttpClientEngine) {
                |    internal companion object {
                |        @JvmSynthetic
                |        fun creer(moteur: HttpClientEngine) = Service(moteur)
                |    }
                |    private val fil = Fil<$sujet, Droit>(moteur, ${q(base)})
                |    val session: StateFlow<SessionActive<$sujet, Droit>?> = fil.session
                |    val etape: StateFlow<EtapeConnexion?> = fil.etape
                |    fun peut(droit: Droit): Boolean = fil.peut(droit)
                |    @JvmSynthetic
                |    internal fun fermerTransport() = fil.fermer()
            """.trimMargin()
        }
        return enTete(paquet, multiple) + """
            |
            |sealed interface Motif {
            |    ${motifs.values.joinToString("\n    ") { "data object $it : Motif" }}
            |    data object SansMotif : Motif
            |    class Code internal constructor(val code: String) : Motif {
            |        override fun toString() = "Motif.Code"
            |    }
            |}
            |
            |$constructeur
            |${fonctions.joinToString("\n\n").prependIndent("    ")}
            |}
            |
            |$projection
            |${lireMotifs.values.joinToString("\n\n")}
            |
            |${classes.joinToString("\n\n")}
            |
        """.trimMargin()
    }

    companion object {
        private val nomsReserves = setOf(
            "Service", "Droit", "Motif", "ResultatAppel", "Champ", "Fil", "SessionActive", "Menu",
            "String", "Int", "Long", "Double", "Boolean", "Unit", "List", "Set",
            "ByteArray", "Nothing", "Instant", "LocalDate", "Fichier", "EtapeConnexion", "Client",
            "Map", "Any", "Pair", "ActionSession", "Connexion", "Defi", "Reponse", "ValeurJson",
            "JsonElement", "JsonNull", "JsonObject", "JsonArray", "JsonPrimitive"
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

internal fun enTete(paquet: String, importeMoteur: Boolean = false) = """
    |package $paquet
    |
    |${if (importeMoteur) "import atelier.mobile.moteur.*" else ""}
    |import io.ktor.client.engine.HttpClientEngine
    |import kotlinx.coroutines.flow.StateFlow
    |import kotlinx.datetime.LocalDate
    |import kotlinx.serialization.json.*
    |import kotlin.time.Instant
    |
""".trimMargin()

internal fun enumDroits(droits: Map<String, String>) = """
    |
    |enum class Droit(internal val code: String) {
    |    ${droits.entries.joinToString(", ") { "${it.value}(${q(it.key)})" }};
    |}
    |
""".trimMargin()

internal fun nommerDroits(codes: List<String>, historique: Boolean): Map<String, String> {
    val parAction = codes.groupBy { enumNom(it.substringAfterLast('#')) }
    val droits = codes.associateWith { droit ->
        val morceaux = droit.split('#')
        require(morceaux.size <= 2 && (morceaux.size == 1 || cheminValide(morceaux.first()))) {
            "droit invalide : $droit"
        }
        val action = enumNom(morceaux.last())
        if (morceaux.size == 2 && (!historique || parAction.getValue(action).size > 1)) {
            enumNom(morceaux.joinToString("_"))
        } else {
            action
        }
    }
    val collisions = droits.entries.groupBy { it.value }.filterValues { it.size > 1 }
    require(collisions.isEmpty()) { "collision des droits : $collisions" }
    return droits
}

internal fun dependances(modele: JsonObject): Set<String> {
    val ids = linkedSetOf<String>()
    fun visiter(ref: JsonObject) {
        when (ref.txt("kind")) {
            "model" -> ids.add(ref.txt("model_id"))
            "array" -> visiter(ref.obj("items"))
        }
    }
    for (cle in listOf("items", "type", "additional_properties")) {
        (modele[cle] as? JsonObject)?.let(::visiter)
    }
    if ("fields" in modele) modele.champs().forEach { visiter(it.obj("type")) }
    return ids
}
