package atelier.mobile.moteur

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PilotePages {
    private val donnees = """{"jeton":"secret-fictif","personne":{"nom":"Mina"},"chemins":["/atelier","/atelier/contact","/a"],"menu":[{"chemin":"/atelier","titre":"Atelier","actions":[],"enfants":[{"chemin":"/atelier/contact","titre":"Contact","actions":[]}]},{"chemin":"/a","titre":"A","actions":[],"enfants":[]}]}"""
    private val doc = "[{\"version\":\"v0.9\"}]".encodeToByteArray()

    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    @Test(timeout = 20_000)
    fun typeDePageInsensibleALaCasse() = runBlocking {
        val moteur = MockEngine { requete ->
            if (requete.url.encodedPath == "/api/connexion") {
                respond(donnees, headers = json)
            } else {
                respond(
                    ByteReadChannel(doc),
                    headers = headersOf(HttpHeaders.ContentType, "Application/A2UI+JSON; charset=UTF-8")
                )
            }
        }
        val service = Service.creer(moteur)
        try {
            assertTrue(service.entrer(Identifiants("Mina", "fictif")) is ResultatAppel.Succes)
            val pages = service.pagesAtelier
            val page = pages.lire("/atelier/contact", requireNotNull(pages.session.value))
            assertTrue(page is ResultatAppel.Succes)
            assertEquals(MEDIA_PAGE, (page as ResultatAppel.Succes).valeur.media)
        } finally {
            service.fermerTransport()
            moteur.close()
        }
    }

    @Test(timeout = 20_000)
    fun lectureEtGesteBornesAuContrat() = runBlocking {
        val recus = mutableListOf<HttpRequestData>()
        var corps = doc
        var media = MEDIA_PAGE
        var statut = 200
        val moteur = MockEngine { requete ->
            recus += requete
            if (requete.url.encodedPath == "/api/connexion") respond(donnees, headers = json) else respond(
                ByteReadChannel(corps),
                HttpStatusCode.fromValue(statut),
                headersOf(HttpHeaders.ContentType to listOf(media), HttpHeaders.ContentLength to listOf("1"))
            )
        }
        val service = Service.creer(moteur)
        try {
            assertTrue(service.entrer(Identifiants("Mina", "fictif")) is ResultatAppel.Succes)
            val pont = service.pagesAtelier
            val identite = requireNotNull(pont.session.value)
            val route = "/atelier/contact"
            assertTrue(pont.permet(route, identite))
            for (path in listOf("/absente", "//a", "/../a", "/a?b=c", "https://lanterne.invalid/a")) {
                assertEquals(ResultatAppel.DroitManquant, pont.lire(path, identite))
                assertEquals(ResultatAppel.DroitManquant, pont.agir(path, identite, "{}"))
            }
            assertEquals(1, recus.size)

            val lu = pont.lire(route, identite) as ResultatAppel.Succes
            assertArrayEquals(doc, lu.valeur.octets)
            assertEquals(MEDIA_PAGE, lu.valeur.media)
            assertEquals("/api/pages/atelier%2Fcontact", recus.last().url.encodedPath)
            assertEquals("Bearer secret-fictif", recus.last().headers[HttpHeaders.Authorization])
            assertEquals("$MEDIA_PAGE, application/problem+json", recus.last().headers[HttpHeaders.Accept])

            val geste = """{"version":"v0.9","action":{"name":"inconnu-pour-l-application"}}"""
            assertTrue(pont.agir(route, identite, geste) is ResultatAppel.Succes)
            val requete = recus.last()
            assertEquals("/api/pages/atelier%2Fcontact/actions", requete.url.encodedPath)
            assertEquals(geste, (requete.body as OutgoingContent.ByteArrayContent).bytes().decodeToString())
            assertEquals(MEDIA_PAGE, requete.body.contentType?.withoutParameters().toString())

            corps = ByteArray(LIMITE_PAGE) { ' '.code.toByte() }
            assertTrue(pont.lire(route, identite) is ResultatAppel.Succes)
            corps += ' '.code.toByte()
            assertEquals(ResultatAppel.HorsContrat(200), pont.lire(route, identite))
            corps = doc
            media = "application/json"
            assertEquals(ResultatAppel.HorsContrat(200), pont.lire(route, identite))
            media = MEDIA_PAGE
            statut = 201
            assertEquals(ResultatAppel.HorsContrat(201), pont.lire(route, identite))

            statut = 422
            corps = """{"errors":[{"pointer":"/action/context/nom","message":"Nom trop court"}]}"""
                .encodeToByteArray()
            assertEquals(ResultatAppel.HorsContrat(422), pont.agir(route, identite, geste))
            media = "application/problem+json"
            val refus = pont.agir(route, identite, geste) as ResultatAppel.Refus
            assertEquals("/action/context/nom", refus.champs.single().champ)
            assertEquals("Nom trop court", refus.champs.single().message)
            corps = ("[".repeat(17) + "0" + "]".repeat(17)).encodeToByteArray()
            assertEquals(ResultatAppel.HorsContrat(422), pont.agir(route, identite, geste))
            corps = ByteArray(LIMITE_REFUS_PAGE + 1) { ' '.code.toByte() }
            assertEquals(ResultatAppel.HorsContrat(422), pont.agir(route, identite, geste))

            val nombre = recus.size
            assertEquals(ResultatAppel.RequeteInvalide, pont.agir(route, identite, "é".repeat(8_193)))
            assertEquals(nombre, recus.size)
            corps = "{}".encodeToByteArray()
            statut = 401
            pont.lire(route, identite)
            assertNull(service.session.value)
        } finally {
            service.fermerTransport()
            moteur.close()
        }
    }

    @Test(timeout = 20_000)
    fun changementDeLangueNeRetireAucunDroit() = runBlocking {
        var appels = 0
        val moteur = MockEngine {
            appels++
            respond(donnees, headers = json)
        }
        val service = Service.creer(moteur)
        try {
            assertTrue(service.entrer(Identifiants("Mina", "fictif")) is ResultatAppel.Succes)
            val pont = service.pagesAtelier
            val identite = requireNotNull(pont.session.value)
            val route = "/atelier/contact"
            service.changerLangue("en")
            // Un droit manquant ferait effacer la saisie de la personne.
            assertEquals(ResultatAppel.Injoignable, pont.lire(route, identite))
            var nonEnvoye = false
            assertEquals(ResultatAppel.Injoignable, pont.agir(route, identite, "{}") { nonEnvoye = true })
            assertTrue(nonEnvoye)
            assertEquals(1, appels)
        } finally {
            service.fermerTransport()
            moteur.close()
        }
    }

    @Test(timeout = 20_000)
    fun imageSurLeTransportAuthentifie() =
        runBlocking {
            val recus = mutableListOf<HttpRequestData>()
            val taille = 256 * 1024
            var corps = ByteArray(taille)
            var media = "image/png"
            var statut = HttpStatusCode.OK
            val moteur =
                MockEngine { requete ->
                    recus += requete
                    if (requete.url.encodedPath == "/api/connexion") {
                        respond(donnees, headers = json)
                    } else {
                        respond(
                            ByteReadChannel(corps),
                            statut,
                            headersOf(
                                HttpHeaders.ContentType to listOf(media),
                                HttpHeaders.ContentLength to listOf("1"),
                                HttpHeaders.Location to listOf("https://images.example/ailleurs.png"),
                            ),
                        )
                    }
                }
            val service = Service.creer(moteur)
            try {
                assertTrue(service.entrer(Identifiants("Mina", "fictif")) is ResultatAppel.Succes)
                val pont = service.pagesAtelier
                val identite = requireNotNull(pont.session.value)

                suspend fun lire() = pont.image("/a", identite, "/pages/images/lucioles.png")
                assertEquals(
                    ResultatAppel.RequeteInvalide,
                    pont.image(
                        "/a",
                        identite,
                        "https://images.example/ailleurs.png",
                    ),
                )
                assertEquals(
                    ResultatAppel.DroitManquant,
                    pont.image(
                        "/absente",
                        identite,
                        "/pages/images/lucioles.png",
                    ),
                )
                assertEquals(1, recus.size)
                assertEquals(taille, (lire() as ResultatAppel.Succes).valeur.size)
                assertEquals("/api/pages/images/lucioles.png", recus.last().url.encodedPath)
                assertEquals("Bearer secret-fictif", recus.last().headers[HttpHeaders.Authorization])
                assertEquals("image/png, application/problem+json", recus.last().headers[HttpHeaders.Accept])
                corps += 0.toByte()
                assertEquals(ResultatAppel.HorsContrat(200), lire())
                corps = doc
                media = "application/json"
                assertEquals(ResultatAppel.HorsContrat(200), lire())
                statut = HttpStatusCode.Found
                val avant = recus.size
                assertEquals(ResultatAppel.Injoignable, lire())
                assertEquals(avant + 1, recus.size)
            } finally {
                service.fermerTransport()
                moteur.close()
            }
        }

    @Test(timeout = 20_000)
    fun arreteLaLectureSansAttendreLaFinDuFlux() = runBlocking {
        val flux = ByteChannel(autoFlush = true)
        val moteur = MockEngine { requete ->
            if (requete.url.encodedPath == "/api/connexion") respond(donnees, headers = json) else respond(
                flux,
                headers = headersOf(HttpHeaders.ContentType, MEDIA_PAGE)
            )
        }
        val service = Service.creer(moteur)
        try {
            assertTrue(service.entrer(Identifiants("Mina", "fictif")) is ResultatAppel.Succes)
            val pont = service.pagesAtelier
            val identite = requireNotNull(pont.session.value)
            launch {
                flux.writeFully(ByteArray(LIMITE_PAGE + 1))
            }
            val resultat = withTimeout(5_000) { pont.lire("/a", identite) }
            assertEquals(ResultatAppel.HorsContrat(200), resultat)
        } finally {
            flux.cancel(null)
            service.fermerTransport()
            moteur.close()
        }
    }

    @Test(timeout = 20_000)
    fun ancetreRetireEtReponseTardive() = runBlocking {
        var menu = donnees
        var pages = 0
        val arrivee = CompletableDeferred<Unit>()
        val terminer = CompletableDeferred<Unit>()
        val moteur = MockEngine { requete ->
            when (requete.url.encodedPath) {
                "/api/connexion" -> respond(menu, headers = json)
                else -> {
                    pages++
                    arrivee.complete(Unit)
                    terminer.await()
                    respond(doc, headers = headersOf(HttpHeaders.ContentType, MEDIA_PAGE))
                }
            }
        }
        val service = Service.creer(moteur)
        try {
            menu = donnees.replace("\"/atelier\",\"/atelier/contact\"", "\"/atelier/contact\"")
            assertTrue(service.entrer(Identifiants("Mina", "fictif")) is ResultatAppel.Succes)
            val pont = service.pagesAtelier
            val premier = requireNotNull(pont.session.value)
            val route = "/atelier/contact"
            assertTrue(service.permetPage(route))
            assertFalse(pont.permet(route, premier))
            assertEquals(ResultatAppel.DroitManquant, pont.lire(route, premier))
            assertEquals(0, pages)
            menu = donnees
            assertTrue(service.entrer(Identifiants("Mina", "fictif")) is ResultatAppel.Succes)
            val courant = requireNotNull(pont.session.value)
            assertFalse(pont.permet(route, premier))
            val tardive = async { pont.lire(route, courant) }
            arrivee.await()
            service.fermerSession()
            terminer.complete(Unit)
            assertEquals(ResultatAppel.SessionFermee, tardive.await())
            assertNull(service.session.value)
            assertEquals(1, pages)
        } finally {
            terminer.complete(Unit)
            service.fermerTransport()
            moteur.close()
        }
    }
}
