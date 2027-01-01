package atelier.mobile.interfaceui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import atelier.mobile.essai.ParcoursAndroid
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NatifTest {
    @get:Rule val parcours = ParcoursAndroid(ActivitePrincipale::class.java)

    @Test
    fun ouvreLaFiche() {
        defaut = InstrumentationRegistry.getArguments().getString("defaut").orEmpty()
        parcours.ouvrir()
        parcours.compose.onNodeWithText("Ouvrir la fiche").performClick()
        parcours.compose.onNodeWithText("Fiche native").assertIsDisplayed()
    }
}
