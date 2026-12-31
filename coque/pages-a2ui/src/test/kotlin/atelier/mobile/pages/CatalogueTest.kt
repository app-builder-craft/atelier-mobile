package atelier.mobile.pages

import androidx.a2ui.model.protocol.A2uiClientEventMessage
import java.nio.ByteBuffer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogueTest {
    private val cas = requireNotNull(javaClass.getResourceAsStream("/catalogue-cas.json"))
        .bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }

    @Test
    fun lesImagesOntLesMemesBornesQueLaPublication() {
        for (casImage in cas.getValue("images").jsonArray) {
            val exemple = casImage.jsonObject
            val octets = ByteBuffer.allocate(exemple.getValue("taille").jsonPrimitive.int)
                .putLong(0x89504E470D0A1A0AuL.toLong())
                .putInt(13).putInt(0x49484452)
                .putInt(exemple.getValue("largeur").jsonPrimitive.int)
                .putInt(exemple.getValue("hauteur").jsonPrimitive.int).array()
            assertEquals(
                exemple.getValue("nom").jsonPrimitive.content,
                exemple.getValue("accepte").jsonPrimitive.boolean,
                runCatching { dimensionsPng(octets) }.isSuccess
            )
        }
    }

    @Test
    fun seulLeCreneauProposeProduitUnGeste() {
        val messages = cas.getValue("pages").jsonArray.first().jsonObject.getValue("messages")
        val doc = lireDocument(messages.toString().encodeToByteArray())
        val instance = "reserver:0:0"
        assertEquals(setOf(instance), doc.gestes.keys)
        val evenement = A2uiClientEventMessage(
            "reserver",
            "catalogue",
            instance,
            0,
            mapOf("creneau" to "nord-proche")
        )
        val (_, corps) = requireNotNull(message(doc, evenement) { null })
        val action = Json.parseToJsonElement(corps).jsonObject.getValue("action").jsonObject
        assertEquals("reserver", action.getValue("sourceComponentId").jsonPrimitive.content)
        assertEquals(
            "nord-proche",
            action.getValue("context").jsonObject
                .getValue("creneau").jsonPrimitive.content
        )
        assertTrue(doc.messages.last().contains("ligne:1"))
    }
}
