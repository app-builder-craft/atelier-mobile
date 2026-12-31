package atelier.mobile.pages

import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class StudioTest {
    private fun lire(page: String) = lireDocument(
        requireNotNull(javaClass.getResourceAsStream("/studio-$page-2026-12-31.json"))
            .use { it.readBytes() }
    )

    @Test
    fun pagesPublieesParLeStudioAvecLesDonneesApresLesComposants() {
        assertEquals("annonce", lire("annonce").surface)
        val page = lire("reservation")
        assertEquals(Champ.Texte, page.champs.getValue("/creneau"))
        assertEquals("nord-proche", page.donnees.getValue("/creneau").jsonPrimitive.content)
        assertEquals(Geste("reserver", mapOf("creneau" to "/creneau")), page.gestes.getValue("envoyer"))
    }
}
