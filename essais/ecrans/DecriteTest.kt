package atelier.mobile.interfaceui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import atelier.mobile.essai.ParcoursAndroid
import atelier.mobile.essai.lanterne
import atelier.mobile.moteur.Groupe
import atelier.mobile.moteur.Identifiants
import atelier.mobile.moteur.Personne
import atelier.mobile.moteur.Session
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DecriteTest {
    @get:Rule val parcours = ParcoursAndroid(ActivitePrincipale::class.java)

    @Test
    fun afficheLeContenuDuService() {
        val chemin = "/contact"
        val entree = Groupe(
            actions = emptyList(),
            chemin = chemin,
            enfants = emptyList(),
            titre = "Contact"
        )
        parcours.faux.lanterne.entrer(
            Session(
                chemins = listOf(chemin),
                jeton = "test-fictif",
                menu = listOf(entree),
                personne = Personne("Mina")
            )
        )
        parcours.faux.parDefaut { lanterne.`lire-page`(document) }
        runBlocking { parcours.faux.service.entrer(Identifiants("Mina", "fictif")) }
        parcours.ouvrir()
        parcours.compose.waitUntil(timeoutMillis = 10_000) {
            parcours.compose.onAllNodesWithText("Envoyer").fetchSemanticsNodes().isNotEmpty()
        }
        parcours.compose.onNodeWithText("Envoyer").assertIsDisplayed()
    }

    private val document = """
        [
          {"version":"v0.9","createSurface":{"surfaceId":"contact",
           "catalogId":"https://a2ui.org/specification/v0_9/catalogs/basic/catalog.json"}},
          {"version":"v0.9","updateComponents":{"surfaceId":"contact","components":[
            {"id":"root","component":"Button","child":"titre","action":{"event":{"name":"contact"}}},
            {"id":"titre","component":"Text","text":"Envoyer"}
          ]}}
        ]
    """.trimIndent()
}
