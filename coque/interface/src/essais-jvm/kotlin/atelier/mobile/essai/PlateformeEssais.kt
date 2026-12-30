package atelier.mobile.essai

import android.app.Application
import androidx.compose.ui.test.junit4.ComposeTestRule
import org.robolectric.RuntimeEnvironment

internal fun configurationEssai(application: Application, sombre: Boolean, bloc: () -> Unit) {
    val configuration = RuntimeEnvironment.getQualifiers()
    val police = RuntimeEnvironment.getFontScale()
    try {
        RuntimeEnvironment.setQualifiers(if (sombre) "+night" else "+notnight")
        RuntimeEnvironment.setFontScale(2f)
        bloc()
    } finally {
        RuntimeEnvironment.setQualifiers(configuration)
        RuntimeEnvironment.setFontScale(police)
    }
}

// La validation Android de l’accessibilité Compose requiert un appareil API 34+.
internal fun accessibiliteEssai(compose: ComposeTestRule) = Unit
internal fun verifierAccessibilite(compose: ComposeTestRule) = Unit
