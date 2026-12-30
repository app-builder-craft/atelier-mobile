package atelier.mobile.moteur

import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.client.request.HttpResponseData
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Test
import java.io.File

private val contrat = Json.parseToJsonElement(File("contrat.json").readText()).jsonObject
private val adresse = contrat.getValue("services").jsonArray.single().jsonObject
    .getValue("base_urls").jsonArray.single().mot("url").trimEnd('/')
val operations = contrat.getValue("operations").jsonArray.associate { it.mot("id") to Operation(it.jsonObject) }

fun JsonElement.mot(cle: String) = jsonObject.getValue(cle).jsonPrimitive.content
fun lire(texte: String) = Json.parseToJsonElement(texte)
val jeton = "Jeton-A-Garder-Secret-601"
val fichier = byteArrayOf(0, 1, 65, -1, 13, 10, 87)
val grandFichier = ByteArray(4097) { (it % 256).toByte() }
val longTexte = "été − texte intégral. ".repeat(170)
val connexion get() = """{"jeton":"$jeton","personne":{"identifiant":"luc"},"menu":[{"titre":"T","chemin":"/${donnees.chemin}","actions":["${donnees.action}"]}],"chemins":["/${donnees.chemin}"]}"""
val entree = """{"identifiant":"luc","mot_de_passe":"test"}"""
fun motif(statut: Int, code: String) = JsonPrimitive("$statut $code")
val horsContrat = JsonPrimitive("hors contrat")
val droitManquant = JsonPrimitive("droit manquant")

class Operation(doc: JsonObject) {
    val verbe = doc.mot("method")
    val url = adresse + doc.mot("path")
    val acces = doc.getValue("access")
    val protege = acces.mot("mode") != "public"
    val droits = acces.jsonObject.getValue("permissions").jsonArray.map { it.jsonPrimitive.content }
    val reponses = doc.getValue("responses").jsonArray.associateBy { it.mot("status").toInt() }
    val succes = reponses.entries.single { it.value.mot("outcome") == "success" }.key
    val requete = doc.getValue("request").jsonObject
    val media = requete["body"]?.jsonObject?.getValue("media_types")?.jsonArray?.single()?.jsonPrimitive?.content
    fun reponse(statut: Int, corps: String): MockRequestHandleScope.() -> HttpResponseData = {
        val media = reponses.getValue(statut).jsonObject["body"]?.mot("media_type")
        respond(corps, HttpStatusCode.fromValue(statut), if (media == null) Headers.Empty else headersOf(HttpHeaders.ContentType, media))
    }
}

data class Cas(
    val id: String,
    val nom: String,
    val reponse: String = donnees.succes.getValue(id),
    val statut: Int = operations.getValue(id).succes,
    val note: JsonElement? = null,
    val curseur: String? = null,
    val octets: ByteArray = fichier,
    val interdit: Boolean = false,
    val attendu: JsonElement = if (reponse.isEmpty()) JsonNull else lire(reponse.replace("14:15:00+02:00", "12:15:00Z")),
    val requete: JsonElement? = donnees.requete(id, note),
)

fun <T> resultat(res: ResultatAppel<T, Motif>, succes: (T) -> JsonElement): JsonElement = when (res) {
    is ResultatAppel.Succes -> succes(res.valeur)
    is ResultatAppel.Refus -> motif(res.statut, donnees.code(res.motif))
    is ResultatAppel.HorsContrat -> horsContrat
    ResultatAppel.DroitManquant -> droitManquant
    ResultatAppel.SessionFermee -> JsonPrimitive("session fermée")
    ResultatAppel.Injoignable -> JsonPrimitive("injoignable")
}

private suspend fun cas(cas: Cas): JsonElement {
    val o = operations.getValue(cas.id)
    val ouverture = operations.getValue("entrer")
    val soucis = mutableListOf<String>()
    var envois = 0
    var initialisation = cas.id != "entrer"
    val moteur = MockEngine { req ->
        if (initialisation) {
            initialisation = false
            check(req.method.value == ouverture.verbe && req.url.toString() == ouverture.url)
            val session = if (cas.interdit) connexion.replace("\"${donnees.action}\"", "\"autre\"") else connexion
            return@MockEngine ouverture.reponse(ouverture.succes, session)(this)
        }
        envois++
        fun verifier(ok: Boolean, nom: String) {
            if (!ok) soucis.add(nom)
        }
        verifier(req.method.value == o.verbe, "verbe")
        verifier(req.url.toString().substringBefore('?') == o.url, "route")
        val query = o.requete.getValue("parameters").jsonArray
        val params = if (cas.curseur == null) emptyMap() else mapOf(query.single().mot("name") to listOf(cas.curseur))
        verifier(req.url.parameters.entries().associate { it.key to it.value } == params, "query opaque")
        verifier(req.headers[HttpHeaders.Authorization] == if (o.protege) "Bearer $jeton" else null, "bearer")
        val mime = req.body.contentType?.withoutParameters()?.toString()
        val bytes = req.body.toByteArray()
        verifier(o.media == mime, "média")
        when (o.media) {
            "application/json" -> verifier(runCatching { lire(bytes.decodeToString()) }.getOrNull() == cas.requete, "JSON envoyé")
            "multipart/form-data" -> {
                val texte = bytes.toString(Charsets.ISO_8859_1)
                val limite = req.body.contentType?.parameter("boundary")
                val modele = o.requete.getValue("body").mot("model_id")
                val champ = contrat.getValue("models").jsonArray.single { it.mot("id") == modele }
                    .jsonObject.getValue("fields").jsonArray.single().mot("name")
                verifier(texte.contains("name=\"$champ\"") && texte.contains("filename=\"a.bin\"") &&
                    texte.endsWith("\r\n\r\n" + cas.octets.toString(Charsets.ISO_8859_1) + "\r\n--$limite--\r\n"), "octets multipart")
            }
            null -> verifier(bytes.isEmpty(), "corps inattendu")
        }
        o.reponse(cas.statut, cas.reponse)(this)
    }
    val service = Service.creer(moteur)
    try {
        if (initialisation) check(service.entrer(Entree("luc", "test")) is ResultatAppel.Succes)
        val obtenu = donnees.appeler(service, cas)
        if (envois != if (cas.interdit) 0 else 1) soucis.add("envois")
        if (obtenu != cas.attendu) soucis.add("résultat ${cas.nom}")
        assertion(cas.nom, soucis.isEmpty(), soucis.joinToString())
        return obtenu
    } finally {
        service.fermerTransport()
        moteur.close()
    }
}

fun assertion(cas: String, condition: Boolean, detail: String = "") {
    if (!condition) throw AssertionError("$cas : $detail")
}

suspend fun comportement(cible: String?): Int {
    var total = 0
    suspend fun jouer(cas: Cas): JsonElement? {
        if (cible != null && cible != cas.nom) return null
        val valeur = cas(cas)
        if (cible == null) println("VERT ${cas.nom}")
        total++
        return valeur
    }
    for ((id, corps) in donnees.succes) {
        val op = operations.getValue(id)
        val attendu = if (id == "entrer") JsonObject(lire(corps).jsonObject - "jeton") else if (corps.isEmpty()) JsonNull else lire(corps.replace("14:15:00+02:00", "12:15:00Z"))
        val valeur = jouer(Cas(id, "$id/nominal", reponse = corps, attendu = attendu))
        if (id == "parcourir") jouer(Cas(id, "$id/page2", """{"navires":[]}""",
            curseur = valeur?.mot("suivant") ?: donnees.curseur))
        if (op.droits.isNotEmpty()) jouer(Cas(id, "$id/sans-droit", interdit = true, attendu = droitManquant))
        for ((statut, description) in op.reponses.filterValues { it.mot("outcome") == "error" }) {
            check(description.mot("status").toInt() == statut)
            val code = donnees.refus(id, statut)
            jouer(Cas(id, "$id/refus-$statut", """{"type":"$code","title":"Refus","status":$statut}""",
                statut = statut, attendu = motif(statut, code)))
        }
    }
    donnees.cas().forEach { jouer(it) }
    return total + securite(cible)
}

class Banc {
    @Test
    fun contratEtSession() = runBlocking {
        check(comportement(null) == donnees.nombre)
    }
}
