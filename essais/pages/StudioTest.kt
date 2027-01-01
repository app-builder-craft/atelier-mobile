package atelier.mobile.pages

import androidx.a2ui.model.protocol.A2uiDataPath
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], manifest = Config.NONE)
class StudioTest {
    private fun lire(page: String) = requireNotNull(lireDocument(
        requireNotNull(javaClass.getResourceAsStream("/studio-$page-2026-12-31.json"))
            .use { it.readBytes() }
    ))

    @Test
    fun pagesPublieesParLeStudioAvecLesDonneesApresLesComposants() {
        assertEquals("annonce", lire("annonce").creation.surfaceId)
        val page = lire("reservation")
        val chemin = A2uiDataPath("/creneau")
        assertEquals(chemin, page.champs.getValue("champ"))
        assertEquals("nord-proche", page.donnees?.value.valeur(chemin))
    }
}
