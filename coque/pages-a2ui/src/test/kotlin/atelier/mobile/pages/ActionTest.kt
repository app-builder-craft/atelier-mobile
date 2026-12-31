package atelier.mobile.pages

import androidx.a2ui.model.protocol.A2uiClientEventMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ActionTest {
    private val document = Document(
        "v0.9",
        "annonce",
        emptyList(),
        emptyMap(),
        emptyMap(),
        mapOf("/nom" to JsonPrimitive(""), "/nul" to JsonNull),
        mapOf("bouton" to Geste("inventer", mapOf("nom" to "/nom", "nul" to "/nul"))),
        emptySet()
    )

    @Test
    fun construitLeMessageOfficiel() {
        val evenement = A2uiClientEventMessage("inventer", "annonce", "bouton", 0)
        val (_, valeur) = requireNotNull(
            message(document, evenement) {
                if (it ==
                    "/nom"
                ) {
                    ""
                } else {
                    null
                }
            }
        )
        val action = Json.parseToJsonElement(valeur).jsonObject.getValue("action").jsonObject
        assertEquals(JsonPrimitive("bouton"), action["sourceComponentId"])
        assertEquals(JsonPrimitive("1970-01-01T00:00:00Z"), action["timestamp"])
        assertEquals(
            mapOf("nom" to JsonPrimitive(""), "nul" to JsonNull),
            action["context"]?.jsonObject
        )
    }

    @Test
    fun origineEtContexteDuGeste() {
        val contenu = mapOf("nom" to "Mina", "nul" to null)
        assertNull(
            message(document, A2uiClientEventMessage("inventer", "autre", "bouton", 0, contenu)) {
                null
            }
        )
        assertNull(
            message(document, A2uiClientEventMessage("autre", "annonce", "bouton", 0, contenu)) {
                null
            }
        )
        assertNull(
            message(document, A2uiClientEventMessage("inventer", "annonce", "absent", 0, contenu)) {
                null
            }
        )
        assertNull(
            message(
                document,
                A2uiClientEventMessage(
                    "inventer",
                    "annonce",
                    "bouton",
                    0,
                    contenu + ("pirate" to "valeur")
                )
            ) { null }
        )
        assertNull(
            message(
                document,
                A2uiClientEventMessage(
                    "inventer",
                    "annonce",
                    "bouton",
                    0,
                    contenu + ("nom" to "a".repeat(MAX_TEXTE + 1))
                )
            ) { null }
        )
    }
}
