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
    fun accepteEtRefuseUnVraiEnvoi() =
        runBlocking {
            ServiceFactice().use { faux ->
                val droits = listOf("creer")
                val menu = listOf(Groupe(droits, "/catalogue", emptyList(), "Catalogue"))
                faux.luth.entrer(Session(listOf("/catalogue"), "jeton-essai", menu, Personne("Camille")))
                faux.luth.creer(ReponseFactice.Refus("Saisie à corriger", mapOf("nom" to "Nom requis")))
                faux.luth.creer(Instrument(famille = "Cordes", id = "i010", nom = "Luth"))
                val service = faux.service
                assertTrue(service.entrer(Identifiants("camille", "essai")) is ResultatAppel.Succes)
                val refus = envoiTemoin(service, SaisieInstrument(famille = "Cordes", nom = ""))
                assertTrue(refus is ResultatAppel.Refus)
                assertEquals("nom", (refus as ResultatAppel.Refus).champs.single().champ)
                assertTrue(
                    envoiTemoin(service, SaisieInstrument(famille = "Cordes", nom = "Luth")) is
                        ResultatAppel.Succes,
                )
                assertEquals(listOf("luth:entrer", "luth:creer", "luth:creer"), faux.appels.map { it.operation })
            }
        }
}
