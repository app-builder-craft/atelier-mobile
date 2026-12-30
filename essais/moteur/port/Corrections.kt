package atelier.mobile.moteur

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.http.encodedPath
import kotlinx.coroutines.*

suspend fun corrections(cible: String?): Int {
    var total = 0
    suspend fun verifier(nom: String, cas: suspend () -> Boolean) {
        if (cible != null && cible != nom) return
        assertion(nom, withTimeout(28_000) { cas() })
        if (cible == null) println("VERT $nom")
        total++
    }

    val media = headersOf(HttpHeaders.ContentType, "application/json")
    verifier("session/lecture-publique") {
        coroutineScope {
            val arrive = CompletableDeferred<Unit>()
            val suite = CompletableDeferred<Unit>()
            val moteur = MockEngine { req ->
                if (req.url.encodedPath == "/simulation") {
                    check(req.headers[HttpHeaders.Authorization] == null)
                    arrive.complete(Unit)
                    suite.await()
                    respond("""{"numero":"OK"}""", HttpStatusCode.OK, media)
                } else respond(connexion, HttpStatusCode.OK, media)
            }
            val service = Service.creer(moteur)
            try {
                val lecture = async { service.simuler(Ordre("7")) }
                arrive.await()
                check(service.entrer(Entree("luc", "test")) is ResultatAppel.Succes)
                suite.complete(Unit)
                lecture.await() is ResultatAppel.Succes
            } finally {
                service.fermerTransport()
                moteur.close()
            }
        }
    }

    verifier("session/sans-refresh") {
        val stockage = object : StockageSession {
            var octets: ByteArray? = null
            override fun lire() = octets
            override fun ecrire(octets: ByteArray) { this.octets = octets }
            override fun effacer() { octets = null }
        }
        var lectures = 0
        val moteur = MockEngine { req ->
            if (req.url.encodedPath == "/sessions") respond(connexion, HttpStatusCode.OK, media)
            else {
                check(req.url.encodedPath == "/ordre" && req.headers[HttpHeaders.Authorization] == "Bearer $jeton")
                lectures++
                respond("", HttpStatusCode.NoContent)
            }
        }
        val service = Service.raccorder(moteur, emptyMap(), stockage)
        val repris = try {
            check(service.entrer(Entree("luc", "test")) is ResultatAppel.Succes)
            Service.raccorder(moteur, emptyMap(), stockage)
        } finally {
            service.fermerTransport()
        }
        try {
            repris.reprendreSession()
            val vue = repris.session.value
            val pret = vue?.personne?.identifiant == "luc" &&
                vue.menu.single().actions == listOf("modifier") && repris.peut(Droit.PORT_MODIFIER)
            val accepte = repris.modifier(Ordre("7")) is ResultatAppel.Succes
            repris.fermerSession()
            pret && accepte && lectures == 1 && stockage.lire() == null
        } finally {
            repris.fermerTransport()
            moteur.close()
        }
    }

    verifier("fichier/actif") { fichierActif() }
    verifier("transport/muet") { serveurMuet() }
    verifier("transport/sans-relance") { ecritureUnique() }
    verifier("transport/503-sans-relance") { refusSansRelance() }
    verifier("transport/lecture-apres-pause") { lectureApresPause() }
    verifier("transport/ecriture-apres-pause") { ecritureApresPause() }
    return total
}
