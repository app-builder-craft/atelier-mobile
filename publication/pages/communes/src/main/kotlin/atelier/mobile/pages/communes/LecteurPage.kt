package atelier.mobile.pages.communes

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import java.time.Instant
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

fun interface LecteurPage {
    fun lire(octets: ByteArray): PageLue?
}

interface PageLue {
    val saisies: Set<String>

    @Composable
    fun Afficher(hote: HotePage, modifier: Modifier)
}

interface HotePage {
    val saisie: Map<String, Any>
    val erreurs: Map<String, String>
    fun saisir(champ: String, valeur: Any, initial: Any?)
    suspend fun image(url: String): ByteArray?
    fun ouvrir(url: String)
    suspend fun agir(geste: GestePage)
    fun refuser()
}

class GestePage(val corps: String, val liaisons: Map<String, String>, val valeur: (String) -> Any?)

fun encoderGeste(
    version: String,
    nom: String,
    surface: String,
    source: String,
    instant: Long,
    contexte: JsonObject
) = buildJsonObject {
    put("version", version)
    put(
        "action",
        buildJsonObject {
            put("name", nom)
            put("surfaceId", surface)
            put("sourceComponentId", source)
            put("timestamp", Instant.ofEpochMilli(instant).toString())
            put("context", contexte)
        }
    )
}.toString()
