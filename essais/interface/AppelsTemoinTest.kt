package atelier.mobile.interfaceui

import androidx.test.ext.junit.runners.AndroidJUnit4
import atelier.mobile.essai.ParcoursAndroid
import atelier.mobile.essai.ReponseFactice
import atelier.mobile.essai.ServiceFactice
import atelier.mobile.essai.luth
import atelier.mobile.moteur.Droit
import atelier.mobile.moteur.Groupe
import atelier.mobile.moteur.Identifiants
import atelier.mobile.moteur.Instrument
import atelier.mobile.moteur.Personne
import atelier.mobile.moteur.Profil
import atelier.mobile.moteur.ResultatAppel
import atelier.mobile.moteur.SaisieInstrument
import atelier.mobile.moteur.Session
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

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

@RunWith(AndroidJUnit4::class)
class RelectureTemoinTest {
    @get:Rule val parcours = ParcoursAndroid(ActivitePrincipale::class.java)

    @Test
    fun relireLaSession() {
        val faux = parcours.faux
        val service = faux.service
        val personne = Personne("Camille")
        val chemins = listOf("/catalogue")
        val groupe = Groupe(listOf("creer"), "/catalogue", emptyList(), "Catalogue")
        val droit = Droit.CATALOGUE_CREER
        faux.luth.entrer(Session(chemins, "jeton-essai", listOf(groupe), personne))
        runBlocking {
            assertTrue(service.entrer(Identifiants("camille", "essai")) is ResultatAppel.Succes)
        }
        parcours.ouvrir()
        val session = service.session.value
        assertTrue(service.permetPage("/catalogue", droit))

        faux.luth.profil(ReponseFactice.Coupure)
        parcours.relireSession()
        assertSame(session, service.session.value)
        assertTrue(service.peut(droit))

        faux.luth.profil(Profil(chemins, listOf(groupe.copy(actions = emptyList())), personne))
        parcours.relireSession()
        assertFalse(service.peut(droit))
        assertTrue(service.permetPage("/catalogue"))

        faux.luth.profil(Profil(emptyList(), emptyList(), personne))
        parcours.relireSession()
        assertFalse(service.permetPage("/catalogue"))

        faux.luth.profil(ReponseFactice.SessionFermee)
        parcours.relireSession()
        assertNull(service.session.value)
        val operations = listOf("luth:entrer") + List(4) { "luth:profil" }
        assertEquals(operations, faux.appels.map { it.operation })
    }
}
