package atelier.mobile.pages.communes

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import atelier.mobile.pages.EtatPage
import org.junit.Test

class BrouillonLangueTest {
    @Test
    fun oublieLesTextesEtGardeLeBrouillon() {
        val brouillon = BrouillonPage(emptyList(), 0)
        brouillon.page = object : PageLue {
            override val saisies = setOf("/nom")

            @Composable
            override fun Afficher(hote: HotePage, modifier: Modifier) = Unit
        }
        brouillon.images["image.png"] = byteArrayOf(1)
        brouillon.valeurs["/nom"] = "Mina"
        brouillon.erreurs = mapOf("/nom" to "Nom trop court")
        brouillon.dernierEnvoi = EtatPage.SansReponse

        brouillon.changerLangue(2)

        check(brouillon.page == null) { "Le document de l’ancienne langue doit disparaître" }
        check(brouillon.images.isEmpty() && brouillon.erreurs.isEmpty())
        check(brouillon.valeurs == mapOf("/nom" to "Mina"))
        check(brouillon.dernierEnvoi == EtatPage.SansReponse)
        check(brouillon.garderIssue)
    }
}
