package atelier.mobile.moteur

import atelier.mobile.moteur.verger.Entree
import atelier.mobile.moteur.verger.Motif
import atelier.mobile.moteur.verger.Pieces
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodedPath
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import org.junit.Test

private val entree = Entree("cueilleur", "mot-de-passe-du-banc")
private const val jeton = "jeton-cueilleur-a-garder"
private const val codePrive = "reference-a-garder"
private fun session(changer: Boolean = false) = """
    {"donnees":{"session":{"jeton":"$jeton","sujet":{"surnom":"Aube"},
      "menus":[{"titre":"Saison","enfants":[
        {"titre":"Arbres","chemin":"/arbres","actions":["lire"]},
        {"titre":"Casiers","chemin":"/casiers","actions":["lire"]},
        {"titre":"Privé","chemin":"/ailleurs","actions":["lire"]}]}],
      "chemins":["/arbres","/casiers"],"changer":$changer}}}
""".trimIndent()
private val defi = """{"donnees":{"defi":"$codePrive","duree":120}}"""
private const val ok = """{"ok":true}"""

private class ContratBanc(nom: String) {
    private val doc = Json.parseToJsonElement(File("contrats/$nom.json").readText()).jsonObject
    val hote = doc.getValue("services").jsonArray.single().jsonObject.getValue("base_urls")
        .jsonArray.single().jsonObject.getValue("url").jsonPrimitive.content.substringAfter("://").trimEnd('/')
    val operations = doc.getValue("operations").jsonArray.associate {
        val operation = it.jsonObject
        operation.getValue("id").jsonPrimitive.content to operation
    }
    fun chemin(id: String) = operations.getValue(id).getValue("path").jsonPrimitive.content
    fun methode(id: String) = operations.getValue(id).getValue("method").jsonPrimitive.content
    fun mime(id: String) = operations.getValue(id).getValue("responses").jsonArray.first()
        .jsonObject.getValue("body").jsonObject.getValue("media_type").jsonPrimitive.content
}

private val verger = ContratBanc("verger")
private val annexe = ContratBanc("annexe")

private fun MockRequestHandleScope.json(corps: String, statut: Int = 200) =
    respond(corps, HttpStatusCode.fromValue(statut), headersOf(HttpHeaders.ContentType, "application/json"))

private suspend fun jouer(
    repondre: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ecran: suspend (Service, List<HttpRequestData>) -> Unit
) {
    val requetes = mutableListOf<HttpRequestData>()
    val moteur = MockEngine { demande ->
        requetes.add(demande)
        repondre(demande)
    }
    val service = Service.creer(moteur)
    try {
        ecran(service, requetes)
    } finally {
        service.fermerTransport()
        moteur.close()
    }
}

suspend fun comportement(cible: String?): Int {
    var total = 0
    suspend fun cas(nom: String, preuve: suspend ((Boolean) -> Unit) -> Unit) {
        if (cible != null && cible != nom) return
        preuve { assertion(nom, it) }
        total++
        if (cible == null) println("VERT $nom")
    }

    cas("adresse/encodage") { valide ->
        jouer({ req -> json(if (req.url.encodedPath == verger.chemin("entrer")) session() else ok) }) { service, req ->
            valide(service.verger.entrer(entree) is ResultatAppel.Succes)
            val cle = "été /?#%2e"
            valide(service.verger.consulter(cle, "autre identifiant", listOf("a,b", "été &"), listOf(1, 2), listOf("a", "b")) is ResultatAppel.Succes)
            val appel = req.last()
            val chemin = verger.chemin("consulter").replace("{cle}", "%C3%A9t%C3%A9%20%2F%3F%23%252e")
            valide(appel.url.encodedPath == chemin && appel.method.value == verger.methode("consulter"))
            valide(appel.url.parameters["cle"] == "autre identifiant")
            valide(appel.url.parameters.getAll("filtres") == listOf("a,b", "été &"))
            valide(appel.url.parameters["rangs"] == "1,2")
            valide(appel.url.toString().contains("lots=a%7Cb"))
        }
    }
    cas("adresse/invalide") { valide ->
        jouer({ json(session()) }) { service, req ->
            valide(service.verger.entrer(entree) is ResultatAppel.Succes)
            val essais = listOf("", " ", ".", "..").map {
                service.verger.consulter(it, "filtre", emptyList(), emptyList(), emptyList())
            }
            valide(essais.all { it == ResultatAppel.RequeteInvalide } && req.size == 1)
        }
    }
    cas("formulaire/octets") { valide ->
        jouer({ json(ok) }) { service, req ->
            val un = byteArrayOf(0, -1, 13, 10, 82)
            val deux = byteArrayOf(1, 6, -10, 3)
            val trois = ByteArray(4001) { (it % 256).toByte() }
            val avec = Pieces("été", 17, Fichier("a.bin", un, "image/png"),
                listOf(Fichier("b.bin", deux), Fichier("c.bin", trois)))
            valide(service.verger.deposer(avec) is ResultatAppel.Succes)
            valide(service.verger.deposer(Pieces("une pièce", 1, Fichier("a.bin", un))) is ResultatAppel.Succes)
            valide(service.verger.deposer(Pieces("sans pièce", 0)) is ResultatAppel.Succes)
            valide(req.all { it.url.encodedPath == verger.chemin("deposer") && it.method.value == verger.methode("deposer") })
            val texte = req.first().body.toByteArray().toString(Charsets.ISO_8859_1)
            valide(texte.contains("name=\"titre\"") && texte.contains("été".toByteArray().toString(Charsets.ISO_8859_1)))
            valide(texte.contains("name=\"priorite\"") && texte.contains("\r\n\r\n17\r\n"))
            valide(texte.contains("image/png") && texte.contains("filename=\"a.bin\""))
            valide(texte.contains("name=\"annexes\"") && texte.contains("filename=\"b.bin\"") && texte.contains("filename=\"c.bin\""))
            valide(listOf(un, deux, trois).all { texte.contains("\r\n\r\n" + it.toString(Charsets.ISO_8859_1) + "\r\n") })
            valide(Regex("filename=").findAll(req[1].body.toByteArray().decodeToString()).count() == 1)
            valide(!req.last().body.toByteArray().decodeToString().contains("filename"))
        }
    }
    cas("fichier/telechargement") { valide ->
        val octets = ByteArray(16 * 1024 * 1024 + 1) { (it % 251).toByte() }
        jouer({
            respond(octets, status = HttpStatusCode.PartialContent, headers = headersOf(
                HttpHeaders.ContentType to listOf(verger.mime("telecharger")),
                HttpHeaders.ContentDisposition to listOf("attachment; filename=fiche.pdf; filename*=UTF-8''%C3%A9t%C3%A9.pdf")
            ))
        }) { service, req ->
            val res = service.verger.telecharger() as? ResultatAppel.Succes
            valide(res?.valeur?.nom == "été.pdf" && res.valeur.type == verger.mime("telecharger") &&
                res.valeur.octets.contentEquals(octets) && req.single().url.encodedPath == verger.chemin("telecharger"))
        }
    }
    cas("refus/hors-declaration") { valide ->
        var n = 0
        jouer({
            when (++n) {
                1 -> respond("passerelle illisible", HttpStatusCode.BadGateway, Headers.Empty)
                2 -> json("""{"message":"Précisez les champs","errors":{"titre":["Obligatoire","Trop court"],"rang":"Absent"}}""", 422)
                3 -> respond("", HttpStatusCode.ServiceUnavailable)
                else -> json(ok, 201)
            }
        }) { service, _ ->
            val a = service.verger.telecharger() as? ResultatAppel.Refus
            val b = service.verger.telecharger() as? ResultatAppel.Refus
            val c = service.verger.telecharger() as? ResultatAppel.Refus
            val d = service.verger.telecharger()
            valide(a?.statut == 502 && a.motif == Motif.SansMotif && a.message == null)
            valide(b?.statut == 422 && b.message == "Précisez les champs" &&
                b.champs.map { it.champ to it.message } == listOf("titre" to "Obligatoire", "titre" to "Trop court", "rang" to "Absent"))
            valide(c?.statut == 503 && c.motif == Motif.SansMotif)
            valide(d == ResultatAppel.HorsContrat(201))
        }
    }
    cas("refus/probleme") { valide ->
        jouer({ req ->
            if (req.url.encodedPath == verger.chemin("entrer")) json(session())
            else json("""{"type":"urn:verger:deja-cueilli","detail":"Essayer après $jeton","title":"Conflit","status":400,
              "errors":[{"field":"arbre","message":"Déjà cueilli"}]}""", 409)
        }) { service, _ ->
            valide(service.verger.entrer(entree) is ResultatAppel.Succes)
            val res = service.verger.consulter("a", "filtre", emptyList(), emptyList(), emptyList()) as? ResultatAppel.Refus
            valide(res?.statut == 409 && res.motif == Motif.DEJA_CUEILLI && res.message == "Essayer après [masqué]" &&
                res.champs.single().message == "Déjà cueilli")
        }
    }
    cas("session/menu-et-services") { valide ->
        jouer({ req -> json(if (req.url.encodedPath == verger.chemin("entrer")) session() else ok) }) { service, req ->
            valide(service.verger.entrer(entree) is ResultatAppel.Succes)
            val menu = service.session.value?.menu?.singleOrNull()
            valide(menu?.titre == "Saison" && menu.enfants.map { it.chemin } == listOf("/arbres", "/casiers"))
            valide(service.peut(Droit.ARBRES_LIRE) && service.peut(Droit.CASIERS_LIRE))
            valide(service.annexe.consulter() is ResultatAppel.Succes)
            valide(req.last().url.host == annexe.hote && req.first().url.host == verger.hote &&
                req.last().url.encodedPath == annexe.chemin("consulter") &&
                req.last().headers[HttpHeaders.Authorization] == "Bearer $jeton")
        }
    }
    cas("session/code-et-obligation") { valide ->
        var finir = false
        jouer({ req ->
            when (req.url.encodedPath) {
                verger.chemin("entrer") -> json(defi)
                verger.chemin("confirmer") -> json(session(true))
                verger.chemin("actualiser") -> json("""{"ok":$finir}""").also { finir = true }
                else -> json(ok)
            }
        }) { service, req ->
            valide(service.verger.entrer(entree) is ResultatAppel.Succes)
            valide((service.etape.value as? EtapeConnexion.CodeRecu)?.dureeSecondes == 120L && service.session.value == null)
            valide(service.annexe.consulter() == ResultatAppel.SessionFermee && req.size == 1)
            valide(service.verger.confirmer("oops") == ResultatAppel.RequeteInvalide && req.size == 1)
            valide(service.verger.confirmer("12 34") is ResultatAppel.Succes)
            val verification = Json.parseToJsonElement(req.last().body.toByteArray().decodeToString()).jsonObject
            valide(verification.getValue("reprise").jsonPrimitive.content == codePrive &&
                verification.getValue("code").jsonPrimitive.content == "1234")
            valide(service.etape.value == EtapeConnexion.Obligation("secret-a-changer"))
            valide(service.annexe.consulter() == ResultatAppel.SessionFermee && req.size == 2 && !service.peut(Droit.CASIERS_LIRE))
            valide(service.verger.actualiser() == ResultatAppel.HorsContrat(200) && service.etape.value != null)
            valide(service.verger.actualiser() is ResultatAppel.Succes && service.etape.value == null && service.session.value == null)
        }
    }
    cas("session/expiration-et-renvoi") { valide ->
        jouer({ req ->
            when (req.url.encodedPath) {
                verger.chemin("entrer") -> json(defi)
                verger.chemin("renvoyer") -> json("""{"secondes":15}""", 429)
                else -> json("""{"message":"Référence $codePrive expirée"}""", 410)
            }
        }) { service, req ->
            valide(service.verger.entrer(entree) is ResultatAppel.Succes)
            valide((service.verger.renvoyer() as? ResultatAppel.Refus)?.statut == 429)
            valide((service.etape.value as? EtapeConnexion.CodeRecu)?.delaiSecondes == 15L)
            valide(service.verger.renvoyer() == ResultatAppel.RequeteInvalide && req.size == 2)
            val res = service.verger.confirmer("1234") as? ResultatAppel.Refus
            valide(res?.statut == 410 && res.message == "Référence [masqué] expirée")
            valide(service.etape.value == null && service.verger.confirmer("1234") == ResultatAppel.SessionFermee && req.size == 3)
        }
    }
    return total
}

class Banc {
    @Test
    fun contratEtSession() = runBlocking {
        check(comportement(null) == 9)
    }
}
