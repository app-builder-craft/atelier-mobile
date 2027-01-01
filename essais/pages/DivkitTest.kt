package atelier.mobile.pages.divkit

import atelier.mobile.pages.communes.GestePage
import atelier.mobile.pages.communes.HotePage
import com.yandex.div.compose.actions.DivActionSource
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], manifest = Config.NONE)
class DivkitTest {
    private val texte = """{"type":"text","text":"Ça marche","font_weight":"bold"}"""

    private fun carte(bloc: String = texte) = """{"log_id":"reservation","states":[{"state_id":0,"div":$bloc}]}""".encodeToByteArray()

    private fun conteneur(vararg items: String) = """{"type":"container","items":[${items.joinToString(",")}]}"""

    @Test
    fun proprieteOfficielleHorsAncienneListe() {
        assertNotNull(lireDivkit(carte()))
    }

    @Test
    fun carteTropGrosse() {
        val valide = carte()
        assertNotNull(lireDivkit(valide.copyOf(16 * 1024).apply { fill(32, valide.size) }))
        assertNull(lireDivkit(valide.copyOf(16 * 1024 + 1).apply { fill(32, valide.size) }))
    }

    @Test
    fun texteInvalide() {
        val octets = carte()
        octets[octets.indexOf(0xc3.toByte())] = 0xff.toByte()
        assertNull(lireDivkit(octets))
    }

    @Test
    fun tropDeBlocs() {
        assertNotNull(lireDivkit(carte(conteneur(*Array(127) { texte }))))
        assertNull(lireDivkit(carte(conteneur(*Array(128) { texte }))))
    }

    @Test
    fun carteTropProfonde() {
        assertNotNull(lireDivkit(carte((1..9).fold(texte) { bloc, _ -> conteneur(bloc) })))
        assertNull(lireDivkit(carte((1..12).fold(texte) { bloc, _ -> conteneur(bloc) })))
    }

    @Test
    fun composantIncomplet() {
        assertNull(lireDivkit(carte(conteneur("""{"type":"text"}""", texte))))
    }

    @Test
    fun imageHorsService() =
        runBlocking {
            val hote = Hote()
            assertNull(chargerImage(hote, "https://example.invalid/atelier.png"))
            assertNull(chargerImage(hote, "/pages/images/atelier.png"))
            assertEquals(listOf("/pages/images/atelier.png"), hote.images)
        }

    @Test
    fun lienHorsApplication() {
        val hote = Hote()
        ouvrirLien(hote, DivActionSource.TAP, "https://example.invalid/atelier")
        ouvrirLien(hote, DivActionSource.TAP, "/reservation")
        assertEquals(listOf("/reservation"), hote.liens)
    }

    @Test
    fun lienSansToucher() {
        val hote = Hote()
        ouvrirLien(hote, DivActionSource.VISIBILITY, "/reservation")
        assertEquals(emptyList<String>(), hote.liens)
    }

    private fun geste(
        origine: DivActionSource = DivActionSource.TAP,
        liaison: String = "@{creneau}",
        champs: Set<String> = setOf("creneau"),
    ) = gesteDivkit(
        origine,
        "envoyer",
        JSONObject("""{"name":"reserver","context":{"creneau":"$liaison"}}"""),
        "reservation",
        champs,
    ) { "123" }

    @Test
    fun gesteSansToucher() {
        assertNotNull(geste())
        assertNull(geste(DivActionSource.VISIBILITY))
    }

    @Test
    fun gesteHorsChamp() {
        assertNull(geste(champs = emptySet()))
    }

    @Test
    fun gesteSansLiaison() {
        assertNull(geste(liaison = "autre"))
    }

    private class Hote : HotePage {
        override val saisie = emptyMap<String, Any>()
        override val erreurs = emptyMap<String, String>()
        val liens = mutableListOf<String>()
        val images = mutableListOf<String>()

        override fun saisir(
            champ: String,
            valeur: Any,
            initial: Any?,
        ) = Unit

        override suspend fun image(url: String): ByteArray? {
            images.add(url)
            return null
        }

        override fun ouvrir(url: String) {
            liens.add(url)
        }

        override suspend fun agir(geste: GestePage) = Unit

        override fun refuser() = Unit
    }
}
