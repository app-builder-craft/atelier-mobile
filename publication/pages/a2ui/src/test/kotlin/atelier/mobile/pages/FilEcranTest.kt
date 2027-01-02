package atelier.mobile.pages

import android.app.Application
import android.content.ComponentName
import android.os.Looper
import androidx.a2ui.model.protocol.A2uiComponentPayload
import androidx.a2ui.model.protocol.A2uiUpdateComponentsMessage
import androidx.activity.ComponentActivity
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import atelier.mobile.pages.communes.GestePage
import atelier.mobile.pages.communes.HotePage
import java.util.concurrent.CopyOnWriteArraySet
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Une page remplie hors du fil de l’écran peut rester vide, sans erreur ni message. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], manifest = Config.NONE)
class FilEcranTest {
    private val compose = createComposeRule()

    @get:Rule
    val regles: RuleChain = RuleChain.outerRule(
        object : ExternalResource() {
            override fun before() {
                val application = ApplicationProvider.getApplicationContext<Application>()
                shadowOf(application.packageManager).addActivityIfNotPresent(
                    ComponentName(application, ComponentActivity::class.java)
                )
            }
        }
    ).around(compose)

    @Test
    fun remplitLaPageSurLeFilDeLEcran() {
        val lu = requireNotNull(
            lireDocument(
                """[
                {"version":"v0.9","createSurface":{"surfaceId":"page","catalogId":"https://a2ui.org/specification/v0_9/catalogs/basic/catalog.json"}},
                {"version":"v0.9","updateComponents":{"surfaceId":"page","components":[{"id":"root","component":"Text","text":"Studio"}]}}
                ]""".encodeToByteArray()
            )
        )
        val fils = CopyOnWriteArraySet<Thread>()
        val temoins = lu.dessin.components.map {
            A2uiComponentPayload(it.id, it.type, Temoin(it.properties, fils))
        }
        val document = Document(
            lu.version,
            lu.creation,
            A2uiUpdateComponentsMessage(lu.dessin.surfaceId, temoins),
            lu.donnees,
            lu.parId
        )

        compose.setContent { document.Afficher(Hote, Modifier) }

        compose.onNodeWithText("Studio").assertIsDisplayed()
        assertEquals(setOf(Looper.getMainLooper().thread), fils.toSet())
    }

    private class Temoin(
        private val valeurs: Map<String, Any?>,
        private val fils: MutableSet<Thread>
    ) : Map<String, Any?> by valeurs {
        override val entries get() = valeurs.entries.also { fils += Thread.currentThread() }
        override val keys get() = valeurs.keys.also { fils += Thread.currentThread() }

        override fun get(key: String) = valeurs[key].also { fils += Thread.currentThread() }

        override fun containsKey(key: String) =
            valeurs.containsKey(key).also { fils += Thread.currentThread() }
    }

    private object Hote : HotePage {
        override val saisie = emptyMap<String, Any>()
        override val erreurs = emptyMap<String, String>()

        override fun saisir(champ: String, valeur: Any, initial: Any?) = Unit

        override suspend fun image(url: String): ByteArray? = null

        override fun ouvrir(url: String) = Unit

        override suspend fun agir(geste: GestePage) = Unit

        override fun refuser() = Unit
    }
}
