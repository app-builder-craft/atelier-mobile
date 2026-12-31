package atelier.mobile.interfaceui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import atelier.mobile.essai.ParcoursAndroid
import atelier.mobile.essai.ReponseFactice
import atelier.mobile.essai.luth
import atelier.mobile.moteur.Droit
import atelier.mobile.moteur.Groupe
import atelier.mobile.moteur.Identifiants
import atelier.mobile.moteur.Personne
import atelier.mobile.moteur.Profil
import atelier.mobile.moteur.ResultatAppel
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

@RunWith(AndroidJUnit4::class)
class ParcoursTemoinTest {
    @get:Rule val parcours = ParcoursAndroid(ActivitePrincipale::class.java)

    @Test
    fun accueilApresRecreation() {
        parcours.ouvrir()
        val accueil = parcours.compose.onNodeWithText(parcours.texte(R.string.accueil))
        accueil.assertIsDisplayed()
        parcours.recreer()
        accueil.assertIsDisplayed()
    }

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
        assertEquals(listOf("luth:entrer") + List(4) { "luth:profil" }, faux.appels.map { it.operation })
    }
}
