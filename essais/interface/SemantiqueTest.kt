package atelier.mobile.interfaceui

import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import atelier.exemple.ChampRecherche
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class SemantiqueTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun unGesteComposeSurLaJvm() {
        compose.setContent {
            Compatibilite {
                var active by remember { mutableStateOf(false) }
                Button(onClick = { active = true }) {
                    Text(if (active) "Activé" else "Activer")
                }
            }
        }
        compose.onNodeWithText("Activer").performClick()
        compose.onNodeWithText("Activé").assertIsDisplayed()
    }

    @Test
    fun uneRechercheLitLaSaisieCourante() {
        compose.setContent {
            var recherche by remember { mutableStateOf("") }
            ChampRecherche(rememberTextFieldState(), "Recherche") { recherche = it }
            Text("Résultat : $recherche")
        }

        val champ = compose.onNode(hasSetTextAction())
        champ.performTextInput("Érable")
        champ.performImeAction()
        compose.onNodeWithText("Résultat : Érable").assertIsDisplayed()
    }
}
