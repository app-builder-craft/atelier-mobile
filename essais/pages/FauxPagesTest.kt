package atelier.mobile.essai

import atelier.mobile.moteur.Groupe
import atelier.mobile.moteur.Identifiants
import atelier.mobile.moteur.Personne
import atelier.mobile.moteur.ResultatAppel
import atelier.mobile.moteur.Session
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class FauxPagesTest {
    @Test
    fun pagesEtGestesProgrammesParLeParcours() = runBlocking {
        ServiceFactice().use { faux ->
            val chemin = "/contact"
            val document = "[{\"version\":\"v0.9\",\"createSurface\":{\"surfaceId\":\"contact\"}}]"
            val corrige = document.replace("contact", "annonce")
            faux.lanterne.entrer(
                Session(
                    chemins = listOf(chemin),
                    jeton = "test-fictif",
                    menu = listOf(Groupe(actions = emptyList(), chemin = chemin, enfants = emptyList(), titre = "Contact")),
                    personne = Personne("Mina")
                )
            )
            faux.lanterne.`lire-page`(document)
            faux.lanterne.`agir-page`(
                ReponseFactice.Refus("Refus test", mapOf("/action/context/nom" to "Nom trop court"))
            )
            faux.lanterne.`agir-page`(corrige)

            val service = faux.service
            service.entrer(Identifiants("Mina", "fictif"))
            val pont = service.pagesAtelier
            val identite = requireNotNull(pont.session.value)
            val lecture = pont.lire(chemin, identite) as ResultatAppel.Succes
            assertEquals(document, lecture.valeur.octets.decodeToString())
            val message = """{"version":"v0.9","action":{"name":"inédit"}}"""
            val refus = pont.agir(chemin, identite, message) as ResultatAppel.Refus
            assertEquals(422, refus.statut)
            assertEquals("Nom trop court", refus.champs.single().message)
            val succes = pont.agir(chemin, identite, message) as ResultatAppel.Succes
            assertEquals(corrige, succes.valeur.octets.decodeToString())
            assertEquals(listOf(message, message), faux.appels.takeLast(2).map(Appel::corps))
        }
    }
}
