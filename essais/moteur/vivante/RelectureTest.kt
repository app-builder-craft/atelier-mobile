package atelier.mobile.moteur

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodedPath
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Test

class RelectureTest {
    private val vue = """{"personne":{"identifiant":"témoin"},"chemins":["/studio"],""" +
        """"menu":[{"chemin":"/studio","titre":"Atelier","actions":["reserver"]}],""" +
        """"changer":false,"confirmation":"ok","permissions":[]}"""
    private val media = headersOf(HttpHeaders.ContentType, "application/json")
    private val droit = Droit.STUDIO_RESERVER
    private val validationCommencee = CompletableDeferred<Unit>()
    private val terminerValidation = CompletableDeferred<Unit>()

    private class Disque : StockageSession {
        private var octets: ByteArray? = null
        override fun ecrire(octets: ByteArray) {
            this.octets = octets
        }
        override fun lire() = octets
        override fun effacer() {
            octets = null
        }
    }

    private fun scenario(
        entrees: List<String> = listOf(vue),
        relire: suspend MockRequestHandleScope.(String?) -> HttpResponseData,
        verifier: suspend CoroutineScope.(Service, Disque, MockEngine) -> Unit
    ) = runBlocking {
        withTimeout(8_000) {
            val projections = ArrayDeque(entrees)
            val stockage = Disque()
            val moteur = MockEngine { requete ->
                when (requete.url.encodedPath) {
                    "/sessions" -> {
                        val entree = projections.removeFirst().removePrefix("{")
                        respond("{\"jeton\":\"cle-test\",$entree", headers = media)
                    }
                    "/valider", "/confirmer" -> {
                        validationCommencee.complete(Unit)
                        terminerValidation.await()
                        respond("[]", headers = media)
                    }
                    "/session-courante" -> relire(requete.headers[HttpHeaders.IfNoneMatch])
                    else -> error("Appel inattendu : ${requete.url.encodedPath}")
                }
            }
            val service = Service.raccorder(moteur, emptyMap(), stockage)
            try {
                verifier(service, stockage, moteur)
            } finally {
                service.fermerTransport()
                moteur.close()
            }
        }
    }

    @Test
    fun langueRelueSansValidateur() = runBlocking {
        val lectures = mutableListOf<Pair<List<String>?, String?>>()
        val moteur = MockEngine { requete ->
            val langue = requete.headers.getAll(HttpHeaders.AcceptLanguage)
            when (requete.url.encodedPath) {
                "/sessions" -> {
                    check(langue == listOf("fr")) { "La connexion doit annoncer le français une seule fois" }
                    respond("{\"jeton\":\"cle-test\"," + vue.removePrefix("{"), headers = media)
                }

                "/session-courante" -> {
                    val etag = requete.headers[HttpHeaders.IfNoneMatch]
                    lectures += langue to etag
                    val reponse = if (langue == listOf("en")) {
                        vue.replace("Atelier", "Workshop")
                    } else {
                        vue
                    }
                    respond(
                        reponse, headers = headersOf(
                            HttpHeaders.ContentType to listOf("application/json"),
                            HttpHeaders.ETag to listOf("\"fixe\"")
                        )
                    )
                }

                else -> error("Appel inattendu : ${requete.url}")
            }
        }
        val disque = Disque()
        val service = Service.raccorder(moteur, emptyMap(), disque)
        try {
            check(service.entrer(Entree("temoin", "mot")) is ResultatAppel.Succes) {
                "La connexion doit annoncer le français une seule fois"
            }
            service.actualiserSession()
            service.actualiserSession()
            service.changerLangue("en")
            check(service.actualisationLangue.value && service.session.value == null)
            check(!service.peut(droit))
            service.actualiserSession()
            check(service.session.value?.menu?.single()?.titre == "Workshop")
            val autreMoteur = MockEngine { error("L’aperçu doit être masqué avant un appel") }
            val restaure = Service.raccorder(autreMoteur, emptyMap(), disque, "fr")
            check(restaure.actualisationLangue.value && restaure.session.value == null)
            restaure.fermerTransport()
            autreMoteur.close()
            service.changerLangue("fr")
            service.actualiserSession()
            check(service.session.value?.menu?.single()?.titre == "Atelier")
            check(lectures == listOf(
                listOf("fr") to null, listOf("fr") to "\"fixe\"",
                listOf("en") to null, listOf("fr") to null
            )) { "Chaque changement doit relire sans validateur" }
        } finally {
            service.fermerTransport()
            moteur.close()
        }
    }

    @Test
    fun etapeAbsente() {
        val incomplete = vue.replace(",\"changer\":false", "")
        val obligation = vue.replace("\"changer\":false", "\"changer\":true")
        scenario(listOf(incomplete, obligation), { respond(incomplete, headers = media) }) { service, _, _ ->
            val refusEntree = service.entrer(Entree("temoin", "mot"))
            check(refusEntree is ResultatAppel.HorsContrat && service.session.value == null) {
                "Une étape absente doit rendre la projection hors contrat"
            }
            check(service.entrer(Entree("temoin", "mot")) is ResultatAppel.Succes)
            val avant = service.session.value
            val etape = service.etape.value
            val refusRelecture = service.actualiserSession()
            check(refusRelecture is ResultatAppel.HorsContrat && service.session.value === avant &&
                service.etape.value == etape && !service.peut(droit)
            ) { "Une étape absente doit rendre la projection hors contrat" }
        }
    }

    @Test
    fun etapeNullePresente() {
        val confirmation = vue.replace("\"confirmation\":\"ok\"", "\"confirmation\":null")
        val incomplete = vue.replace(",\"confirmation\":\"ok\"", "")
        scenario(listOf(confirmation), { respond(incomplete, headers = media) }) { service, _, _ ->
            check(service.entrer(Entree("temoin", "mot")) is ResultatAppel.Succes)
            check(!service.peut(droit))
            check(service.actualiserSession() is ResultatAppel.HorsContrat && !service.peut(droit))
        }
    }

    @Test
    fun reconnexionApresRelecture() {
        val obligation = vue.replace("\"changer\":false", "\"changer\":true")
        scenario(listOf(obligation), { respond(vue, headers = media) }) { service, stockage, _ ->
            check(service.entrer(Entree("temoin", "mot")) is ResultatAppel.Succes)
            val validation = async { service.valider() }
            validationCommencee.await()
            check(service.actualiserSession() is ResultatAppel.Succes && service.peut(droit))
            terminerValidation.complete(Unit)
            check(validation.await() is ResultatAppel.Succes)
            check(service.session.value == null && stockage.lire() == null) {
                "L’étape validée doit fermer la session même si la relecture l’a levée"
            }
        }
    }

    @Test
    fun validationSimplePreserveLaPremiereEtape() {
        val confirmation = vue.replace("\"confirmation\":\"ok\"", "\"confirmation\":null")
        val deuxEtapes = confirmation.replace("\"changer\":false", "\"changer\":true")
        scenario(listOf(confirmation), { respond(deuxEtapes, headers = media) }) { service, _, _ ->
            check(service.entrer(Entree("temoin", "mot")) is ResultatAppel.Succes)
            val validation = async { service.confirmer() }
            validationCommencee.await()
            check(service.actualiserSession() is ResultatAppel.Succes)
            terminerValidation.complete(Unit)
            check(validation.await() is ResultatAppel.Succes)
            check(service.etape.value == EtapeConnexion.Obligation("changement"))
        }
    }

    @Test
    fun validationAncienneNeFermePasLaNouvelleSession() {
        val obligation = vue.replace("\"changer\":false", "\"changer\":true")
        scenario(listOf(obligation, vue), { respond(vue, headers = media) }) { service, _, _ ->
            check(service.entrer(Entree("temoin", "mot")) is ResultatAppel.Succes)
            val validation = async { service.valider() }
            validationCommencee.await()
            check(service.entrer(Entree("temoin", "mot")) is ResultatAppel.Succes)
            terminerValidation.complete(Unit)
            check(validation.await() == ResultatAppel.SessionFermee && service.peut(droit))
        }
    }

    @Test
    fun champsDeProjectionAbsents() {
        val projection = jsonMoteur.parseToJsonElement(vue).jsonObject
        val invalides = listOf("menu", "chemins", "personne", "permissions").map {
            JsonObject(projection - it)
        } + JsonObject(projection + ("menu" to JsonNull))
        for (invalide in invalides) {
            scenario(relire = { respond(invalide.toString(), headers = media) }) { service, disque, _ ->
                check(service.entrer(Entree("temoin", "mot")) is ResultatAppel.Succes)
                val avant = service.session.value
                val sauvegarde = disque.lire()
                check(service.actualiserSession() is ResultatAppel.HorsContrat &&
                    service.session.value === avant && service.peut(droit) && disque.lire() === sauvegarde
                ) { "Une projection incomplète doit laisser la session précédente" }
            }
        }
    }

    @Test
    fun menuNulALaConnexion() {
        val sansMenu = vue.replace(Regex("\"menu\":\\[.*?\\}\\]"), "\"menu\":null")
        check(sansMenu != vue)
        scenario(listOf(sansMenu), { respond(vue, headers = media) }) { service, _, _ ->
            check(service.entrer(Entree("temoin", "mot")) is ResultatAppel.Succes)
            check(service.session.value?.menu?.isEmpty() == true && !service.peut(droit)) {
                "Un menu nul à la connexion ouvre une session sans menu"
            }
            check(service.actualiserSession() is ResultatAppel.Succes && service.peut(droit))
        }
    }

    @Test
    fun apercuDuneAncienneVersion() {
        val etag = JsonPrimitive("version-1").toString()
        val avecValidateur = headersOf(
            HttpHeaders.ContentType to listOf("application/json"),
            HttpHeaders.ETag to listOf(etag)
        )
        scenario(relire = { validateur ->
            if (validateur == null) respond(vue, headers = avecValidateur)
            else respond("", HttpStatusCode.NotModified, avecValidateur)
        }) { service, disque, moteur ->
            check(service.entrer(Entree("temoin", "mot")) is ResultatAppel.Succes)
            check(service.actualiserSession() is ResultatAppel.Succes)
            check("etag" !in jsonMoteur.parseToJsonElement(disque.lire()!!.decodeToString()).jsonObject)

            val ancienCatalogue = Conservation(
                disque, Personne.serializer(),
                mapOf("studio" to "https://studio-lucioles.example"), emptyList(), Droit::code
            )
            ancienCatalogue.enregistrer(checkNotNull(ancienCatalogue.lire()))
            val ancienApercu = jsonMoteur.parseToJsonElement(disque.lire()!!.decodeToString()).jsonObject
            disque.ecrire(JsonObject(ancienApercu + ("etag" to JsonPrimitive(etag))).toString().encodeToByteArray())

            val nouveau = Service.raccorder(moteur, emptyMap(), disque)
            try {
                check(nouveau.session.value != null && !nouveau.peut(droit))
                check(nouveau.actualiserSession() is ResultatAppel.Succes && nouveau.peut(droit)) {
                    "La première relecture doit ignorer le validateur enregistré par l’ancienne version"
                }
            } finally {
                nouveau.fermerTransport()
            }
        }
    }

    @Test
    fun refuseLesAutresSuccesHttp() {
        val sansDroit = vue.replace("\"reserver\"", "")
        for (statut in listOf(HttpStatusCode.Created, HttpStatusCode.NoContent, HttpStatusCode.PartialContent)) {
            scenario(relire = { respond(sansDroit, statut, media) }) { service, disque, _ ->
                check(service.entrer(Entree("temoin", "mot")) is ResultatAppel.Succes)
                val avant = service.session.value
                val sauvegarde = disque.lire()
                val resultat = service.actualiserSession()
                check(resultat is ResultatAppel.HorsContrat &&
                    service.session.value === avant && service.peut(droit) && disque.lire() === sauvegarde
                ) { "Un succès HTTP autre que 200 ou 304 doit laisser la session précédente" }
            }
        }
    }
}
