package atelier.mobile.pages

import androidx.a2ui.compose.runtime.A2uiMessageProcessor
import androidx.a2ui.compose.ui.catalog.A2uiBasicCatalogV1
import androidx.a2ui.engine.model.A2uiCoreSurfaceModel
import androidx.a2ui.model.protocol.A2uiClientEventMessage
import androidx.a2ui.model.protocol.A2uiDataPath
import androidx.a2ui.model.protocol.A2uiExecutionContext
import androidx.compose.material3.a2ui.catalog.MaterialA2uiBasicCatalogV1Defaults
import androidx.compose.material3.a2ui.catalog.materialA2uiBasicCatalogV1
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], manifest = Config.NONE)
class ActionTest {
    @Test
    fun liaisonNulleDansUnGesteOfficiel() = runBlocking {
        withTimeout(5_000) {
            val document = requireNotNull(lireDocument(
                """[
                {"version":"v0.9","createSurface":{"surfaceId":"page","catalogId":"https://a2ui.org/specification/v0_9/catalogs/basic/catalog.json"}},
                {"version":"v0.9","updateComponents":{"surfaceId":"page","components":[{"id":"root","component":"Text","text":"Studio"}]}}
                ]""".encodeToByteArray()
            ))
            val defaults = MaterialA2uiBasicCatalogV1Defaults
            val catalogue = materialA2uiBasicCatalogV1(
                defaults.image { _, _, _, _, _ -> },
                defaults.video { _, _, _ -> },
                defaults.audioPlayer { _, _, _, _ -> },
                object : A2uiBasicCatalogV1.Functions {
                    override fun openUrl(url: String, executionContext: A2uiExecutionContext) = Unit
                }
            )
            val processeur = A2uiMessageProcessor(listOf(catalogue))
            val collecte = launch { processeur.collectMessages() }
            try {
                processeur.processMessage(document.creation)
                val surface = processeur.activeSurfaces.first { it.isNotEmpty() }.single() as A2uiCoreSurfaceModel
                val nom = A2uiDataPath("/nom")
                val vide = A2uiDataPath("/vide")
                surface.dataModel.update(A2uiDataPath("/"), mapOf("nom" to "Mina", "vide" to null))
                val contexte = mapOf("nom" to mapOf("path" to "/nom"), "vide" to mapOf("path" to "/vide"))
                val action = mapOf("event" to mapOf("name" to "inventer", "context" to contexte))
                val retour = async(start = CoroutineStart.UNDISPATCHED) {
                    processeur.outboundEvents.filterIsInstance<A2uiClientEventMessage>().first()
                }
                surface.dispatchAction("root", action)
                val geste = retour.await()
                assertEquals(emptyMap<String, Any>(), geste.context)
                val corps = requireNotNull(encoder(document, geste, contexte, mapOf("nom" to nom, "vide" to vide), surface))
                val contexteEnvoye = Json.parseToJsonElement(corps).jsonObject.getValue("action").jsonObject["context"]
                assertEquals(JsonPrimitive("Mina"), contexteEnvoye?.jsonObject?.get("nom"))
                assertEquals(JsonNull, contexteEnvoye?.jsonObject?.get("vide"))
            } finally {
                collecte.cancelAndJoin()
            }
        }
    }
}
