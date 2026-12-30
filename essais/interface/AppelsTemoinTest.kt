package atelier.mobile.interfaceui

import atelier.mobile.essai.ReponseFactice
import atelier.mobile.essai.ServiceFactice
import atelier.mobile.essai.luth
import atelier.mobile.moteur.Groupe
import atelier.mobile.moteur.Identifiants
import atelier.mobile.moteur.Instrument
import atelier.mobile.moteur.Personne
import atelier.mobile.moteur.ResultatAppel
import atelier.mobile.moteur.SaisieInstrument
import atelier.mobile.moteur.Session
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppelsTemoinTest {
    @Test
    fun accepteEtRefuseUnVraiEnvoi() = runBlocking {
        ServiceFactice().use { faux ->
            val droits = listOf("creer")
            val chemins = listOf("/catalogue")
            val menu = listOf(Groupe(droits, "/catalogue", emptyList(), "Catalogue"))
            val session = Session(chemins, "jeton-essai", menu, Personne("Camille"))
            val erreur = ReponseFactice.Refus("Saisie à corriger", mapOf("nom" to "Nom requis"))
            faux.luth.entrer(session)
            faux.luth.creer(erreur)
            faux.luth.creer(Instrument(famille = "Cordes", id = "i010", nom = "Luth"))
            val service = faux.service
            assertTrue(service.entrer(Identifiants("camille", "essai")) is ResultatAppel.Succes)
            val refus = envoiTemoin(service, SaisieInstrument(famille = "Cordes", nom = ""))
            assertTrue(refus is ResultatAppel.Refus)
            assertEquals("nom", (refus as ResultatAppel.Refus).champs.single().champ)
            val succes = envoiTemoin(service, SaisieInstrument(famille = "Cordes", nom = "Luth"))
            assertTrue(succes is ResultatAppel.Succes)
            val operations = faux.appels.map { it.operation }
            assertEquals(listOf("luth:entrer", "luth:creer", "luth:creer"), operations)
        }
    }
}
