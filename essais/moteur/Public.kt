package atelier.mobile.moteur

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import org.junit.Test

class Public {
    @Test
    fun sansSession() = runBlocking {
        val moteur = MockEngine { requete ->
            check(requete.headers[HttpHeaders.Authorization] == null)
            respond("""{"numero":"OK","information":"extension admise"}""",
                headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val service = Service.creer(moteur)
        try {
            val retour = service.simuler(Ordre("7"))
            check(retour is ResultatAppel.Succes && retour.valeur == Resultat.EnAccord(Accord("OK")))
            check(service.session.value == null)
            println("VERT service public et union ouverte")
        } finally {
            service.fermerTransport()
            moteur.close()
        }
    }
}
