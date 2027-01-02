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
internal fun JsonObject.txt(cle: String) = getValue(cle).jsonPrimitive.content
internal fun JsonObject.bool(cle: String) = getValue(cle).jsonPrimitive.boolean
internal fun JsonObject.entier(cle: String) = getValue(cle).jsonPrimitive.int
internal fun JsonObject.liste(cle: String) = getValue(cle).jsonArray.map { it.jsonObject }
internal fun JsonObject.textes(cle: String) =
    getValue(cle).jsonArray.map { it.jsonPrimitive.content }
internal fun JsonObject.champs() = liste("fields")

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
    init {
        require(
            doc.txt("kind") == "backend-contract" &&
                doc.txt("schema_version") in setOf("1.0.0", "1.1.0", "1.2.0")
        ) {
            "sorte ou version du contrat non prise en charge"
        }
    }
    val proprietaireJvm = "atelier/mobile/moteur/" +
        if (multiple) "$identifiant/Client" else "Service"
    val appels = linkedMapOf<String, String>()
    val reponsesEssai = mutableListOf<String>()

    val id = doc.obj("contract").txt("id")
    var session: Session? = null
    lateinit var droits: Map<String, String>
    val service = doc.liste("services").single()
    val base = contexte("adresse du service ${service.txt("id")}") {
        require("runtime_binding" !in service) { "adresse dynamique non prise en charge" }
        val url = URI(service.liste("base_urls").single().txt("url"))
        val protocoleValide = url.scheme == "https" ||
            (url.scheme == "http" && url.host in setOf("localhost", "127.0.0.1"))
        require(
            protocoleValide && url.host != null && url.rawUserInfo == null &&
                url.rawQuery == null && url.rawFragment == null &&
                cheminValide(url.rawPath.ifEmpty { "/" })
        ) {
            "une seule adresse HTTPS canonique est requise, sauf en boucle locale"
        }
        url.toASCIIString().trimEnd('/')
    }
    val operations = doc.liste("operations").let { liste ->
        liste.associateBy { it.txt("id") }.also {
            require(it.size == liste.size) { "identifiants d’opération dupliqués" }
        }
    }
    val modeles = doc.liste("models").associateBy { it.txt("id") }
    val securites = doc.liste("security_schemes").associateBy { it.txt("id") }
    val droitsDeclares = operations.values.flatMap {
        it.obj("access").textes("permissions")
    }.distinct()
    val motifs = linkedMapOf<String, String>()
    val optionnelles = linkedMapOf<String, String>()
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
        val fonctions = operations.keys.groupBy(::membre).values.filter { it.size > 1 }
        require(fonctions.isEmpty()) { "collision des opérations : $fonctions" }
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

    fun rendre(pages: Pages?): String {
        operations.values.forEach { operation ->
            val reponse = operation.liste("responses").firstOrNull {
                "bodies" in it &&
                    !(
                        pages?.contrat === this && operation.txt("id") in pages.operations &&
                            it.entier("status") == 200
                        )
            }
                ?: return@forEach
            val medias = reponse.liste("bodies").joinToString(", ") { it.txt("media_type") }
            throw IllegalArgumentException(
                "opération ${operation.txt("id")} — HTTP ${reponse.entier("status")} : " +
                    "plusieurs types de réponse non pris en charge ($medias)"
            )
        }
        val fonctions = operations.values.mapNotNull { op ->
            val id = op.txt("id")
            if (pages?.contrat === this && id in pages.operations) return@mapNotNull null
            if (session?.permetOperation(this, op) == false) {
                require(session?.role(this, id) == null) {
                    "opération de session absente de protected_operations : $id"
                }
                avertir("Opération écartée : $id — absente de protected_operations")
                return@mapNotNull null
            }
            if (session?.estSignal(this, id) == true) return@mapNotNull null
            if (op.liste("responses").any {
                    (it["body"] as? JsonObject)?.txt("media_type") ==
                        "text/event-stream"
                }
            ) {
                avertir("Opération écartée : $id — signal sans liaison session_refresh")
                return@mapNotNull null
            }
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
        val noms = utilises.map(::nom)
        require(
            noms.toSet().size == noms.size && noms.none {
                it in nomsReserves || it.startsWith("SerieOptionnelle")
            }
        ) { "collision des modèles : $noms" }
        val classes = utilises.map(::sourceModele) + optionnelles.values
        avertir("Moteur $identifiant : ${fonctions.size}/${operations.size} opérations fabriquées")
        val sujet = session?.sujet ?: "Nothing"
        val proprietaire = session?.proprietaire
        val sujetQualifie = if (proprietaire != null && proprietaire !== this) {
            "${proprietaire.paquet}.$sujet"
        } else {
            sujet
        }
        val constructeur = if (multiple) {
            "class Client internal constructor(private val fil: Fil<$sujetQualifie, Droit>, private val adresseService: String) {"
        } else {
            service(session, listOf(this), pages)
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
            "JsonElement", "JsonNull", "JsonObject", "JsonArray", "JsonPrimitive", "Serializable",
            "SerialName", "Optionnelle", "IntJson", "DoubleJson", "BooleanJson", "Union",
            "ListSerializer", "MapSerializer", "PieceJointe", "Conservation", "StockageSession"
        )
    }
}

internal fun cheminValide(chemin: String) =
    chemin.startsWith('/') && chemin.split('/').drop(1).dropLastWhile { it.isEmpty() }.all {
        it.matches(Regex("[A-Za-z0-9._~-]+")) && it !in setOf(".", "..")
    } && "//" !in chemin

internal fun service(session: Session?, clients: List<Contrat>, pages: Pages?): String {
    val sujet = session?.let { "${it.proprietaire.paquet}.${it.sujet}" } ?: "Nothing"
    val adresses = clients.joinToString(", ") { "${q(it.identifiant)} to ${q(it.base)}" }
    val conservation = if (session?.surAppareil == true) {
        "stockage?.let { Conservation(it, ${session.serialiseur}, adresses, Droit.entries, Droit::code) }"
    } else {
        "null"
    }
    val reprise = session?.appelReprise?.let {
        "suspend fun actualiserSession() = $it"
    }.orEmpty()
    val intervalle = session?.intervalle
    val relisible = session?.appelReprise != null
    val repriseAutomatique = if (relisible) {
        "if (fil.connecte) actualiserSession()"
    } else {
        ""
    }
    val suivi = if (relisible) {
        "fil.suivre(reseaux, ${session?.adresseSignal ?: "null"}) { " +
            "if (sessionVivante || actualisationLangue.value) reprendreSession() }"
    } else {
        ""
    }
    val sourcePages = if (pages != null) " : SourcePages" else ""
    val propriete = if (pages != null) "override val" else "val"
    val parametreFil = intervalle?.let { "${it}L" } ?: "null"
    return """
        |class Service private constructor(
        |    moteur: HttpClientEngine,
        |    private val adresses: Map<String, String>,
        |    stockage: StockageSession?,
        |    langue: String
        |)$sourcePages {
        |    companion object {
        |        private val adressesParDefaut = mapOf($adresses)
        |        val appareil: Boolean = ${session?.surAppareil == true}
        |        val sessionVivante: Boolean = ${intervalle != null}
        |        val sessionRelisible: Boolean = $relisible
        |        @JvmSynthetic
        |        internal fun creer(moteur: HttpClientEngine) = raccorder(moteur, emptyMap(), null)
        |
        |        @JvmSynthetic
        |        fun raccorder(moteur: HttpClientEngine, adresses: Map<String, String>, stockage: StockageSession?, langue: String = "fr"): Service {
        |            require(adresses.keys.all { it in adressesParDefaut })
        |            return Service(moteur, adressesParDefaut + adresses, stockage, langue)
        |        }
        |    }
        |    private val fil = Fil<$sujet, Droit>(moteur, $conservation, $parametreFil, langue, $relisible)
        |    val actualisationLangue: StateFlow<Boolean> = fil.actualisationLangue
        |    @JvmSynthetic
        |    suspend fun changerLangue(langue: String) = fil.changerLangue(langue)
        |    $propriete session: StateFlow<SessionActive<$sujet, Droit>?> = fil.session
        |    $propriete etape: StateFlow<EtapeConnexion?> = fil.etape
        |    fun peut(droit: Droit): Boolean = fil.peut(droit)
        |    fun permetPage(chemin: String, vararg droits: Droit): Boolean = fil.permetPage(chemin, droits.toSet())
        |    suspend fun fermerSession() = fil.oublier()
        |    $reprise
        |    @JvmSynthetic
        |    suspend fun reprendreSession() { $repriseAutomatique }
        |    @JvmSynthetic
        |    @Suppress("UNUSED_PARAMETER")
        |    suspend fun suivreSession(reseaux: Flow<Boolean>) { $suivi }
        |    @JvmSynthetic
        |    internal fun fermerTransport() = fil.fermer()${pages?.source.orEmpty()}
    """.trimMargin()
}

internal fun enTete(paquet: String, importeMoteur: Boolean = false) = """
    |@file:kotlinx.serialization.UseSerializers(
    |    atelier.mobile.moteur.IntJson::class, atelier.mobile.moteur.DoubleJson::class,
    |    atelier.mobile.moteur.BooleanJson::class,
    |)
    |
    |package $paquet
    |
    |${if (importeMoteur) "import atelier.mobile.moteur.*" else ""}
    |import io.ktor.client.engine.HttpClientEngine
    |import kotlinx.coroutines.flow.Flow
    |import kotlinx.coroutines.flow.StateFlow
    |import kotlinx.datetime.LocalDate
    |import kotlinx.serialization.*
    |import kotlinx.serialization.builtins.*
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

internal fun nommerDroits(codes: List<String>): Map<String, String> {
    val droits = codes.associateWith { enumNom(it.replace('#', '_')) }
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
