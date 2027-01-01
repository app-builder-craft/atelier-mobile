package atelier.mobile.pages

import androidx.compose.material3.SliderState
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], manifest = Config.NONE)
class DocumentTest {
    private fun page(composants: String, donnees: String = "{}") = lireDocument(
        """[
        {"version":"v0.9","createSurface":{"surfaceId":"page","catalogId":"https://a2ui.org/specification/v0_9/catalogs/basic/catalog.json"}},
        {"version":"v0.9","updateComponents":{"surfaceId":"page","components":[$composants]}},
        {"version":"v0.9","updateDataModel":{"surfaceId":"page","path":"/","value":$donnees}}
        ]""".encodeToByteArray()
    )

    @Test
    fun refuseJsonOuMessageInvalide() {
        assertNull(lireDocument("[{".encodeToByteArray()))
        assertNull(
            lireDocument(
                """[{"version":"v0.9","createSurface":{"surfaceId":16}}]""".encodeToByteArray()
            )
        )
    }

    @Test
    fun profondeurJsonAvantParseur() {
        val racine = """{"id":"root","component":"Text","text":"Studio"}"""
        assertNotNull(page(racine))
        assertNull(page(racine, """{"valeur":${"[".repeat(60)}null${"]".repeat(60)}}"""))
    }

    @Test
    fun refuseUneBoucle() {
        assertNull(page("""{"id":"root","component":"Column","children":["root"]}"""))
    }

    @Test
    fun profondeurDuGraphe() {
        fun chaine(taille: Int) = (1..taille).joinToString(",") {
            val id = if (it == 1) "root" else "v$it"
            if (it == taille) {
                """{"id":"$id","component":"Text","text":"Studio"}"""
            } else {
                """{"id":"$id","component":"Card","child":"v${it + 1}"}"""
            }
        }
        assertNotNull(page(chaine(16)))
        assertNull(page(chaine(17)))
    }

    @Test
    fun compteLesVuesDuGabarit() {
        val composants = """
            {"id":"root","component":"List","children":{"componentId":"ligne","path":"/lignes"}},
            {"id":"ligne","component":"Text","text":{"path":"nom"}}
        """
        fun modele(n: Int) =
            """{"lignes":[${List(n) { """{"nom":"Studio"}""" }.joinToString(",")}]}"""
        assertNotNull(page(composants, modele(127)))
        assertNull(page(composants, modele(128)))
    }

    @Test
    fun refuseListeImbriqueeEtCleLazyEnDouble() {
        val liste = """{"id":"liste","component":"List","children":[]}"""
        assertNull(page("""{"id":"root","component":"Column","children":["liste"]},$liste"""))
        val texte = """{"id":"titre","component":"Text","text":"Studio"}"""
        assertNull(page("""{"id":"root","component":"List","children":["titre","titre"]},$texte"""))
    }

    @Test
    fun leCurseurMaterialAlloueUnTableauParPas() {
        // A2UI alpha03 calcule ce nombre de pas pour min = 0 et max = 2 147 483 648.
        assertThrows(NegativeArraySizeException::class.java) { SliderState(steps = 2_147_483_646) }
    }
}
