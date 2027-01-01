package atelier.mobile.pages

import android.util.JsonReader
import android.util.JsonToken
import androidx.a2ui.compose.runtime.A2uiMessageParser
import androidx.a2ui.model.protocol.A2uiComponentPayload
import androidx.a2ui.model.protocol.A2uiCreateSurfaceMessage
import androidx.a2ui.model.protocol.A2uiDataPath
import androidx.a2ui.model.protocol.A2uiUpdateComponentsMessage
import androidx.a2ui.model.protocol.A2uiUpdateDataModelMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal class Document(
    val version: String,
    val creation: A2uiCreateSurfaceMessage,
    val dessin: A2uiUpdateComponentsMessage,
    val donnees: A2uiUpdateDataModelMessage?,
    val parId: Map<String, A2uiComponentPayload>
) {
    val champs = parId.values.mapNotNull { c ->
        if (c.type !in champsModifiables) return@mapNotNull null
        val path = liaison(c.properties["value"]) ?: return@mapNotNull null
        if (path.startsWith("/")) c.id to A2uiDataPath(path) else null
    }.toMap()
}

private val champsModifiables =
    setOf("TextField", "CheckBox", "ChoicePicker", "Slider", "DateTimeInput")

internal fun liaison(valeur: Any?): String? =
    (valeur as? Map<*, *>)?.takeIf { it.size == 1 }?.get("path") as? String

internal fun lireDocument(octets: ByteArray): Document? = try {
    val texte = octets.decodeToString(throwOnInvalidSequence = true)
    JsonReader(texte.reader()).use { bornerJson(it, 0) }
    val objets = Json.parseToJsonElement(texte).jsonArray
    val parseur = A2uiMessageParser()
    val messages = objets.map { parseur.parse(it.toString()) }
    val creation = messages.first() as A2uiCreateSurfaceMessage
    val dessin = messages.filterIsInstance<A2uiUpdateComponentsMessage>().single()
    val donnees = messages.filterIsInstance<A2uiUpdateDataModelMessage>().singleOrNull()
    require(messages.size == if (donnees == null) 2 else 3)
    require(
        messages.all { it.surfaceId == creation.surfaceId } &&
            (donnees == null || donnees.path == "/")
    )
    val parId = dessin.components.associateBy { it.id }
    require(parId.size == dessin.components.size && parId.size <= 128)
    bornerVues(parId, donnees?.value)
    Document(
        objets.first().jsonObject.getValue("version").jsonPrimitive.content,
        creation,
        dessin,
        donnees,
        parId
    )
} catch (_: Exception) {
    null
}

// Le parseur AndroidX et son modèle parcourent certaines valeurs récursivement.
private fun bornerJson(lire: JsonReader, profondeur: Int) {
    require(profondeur <= 24)
    when (lire.peek()) {
        JsonToken.BEGIN_ARRAY -> {
            lire.beginArray()
            while (lire.hasNext()) bornerJson(lire, profondeur + 1)
            lire.endArray()
        }

        JsonToken.BEGIN_OBJECT -> {
            lire.beginObject()
            while (lire.hasNext()) {
                lire.nextName()
                bornerJson(lire, profondeur + 1)
            }
            lire.endObject()
        }

        else -> lire.skipValue()
    }
}

private fun bornerVues(parId: Map<String, A2uiComponentPayload>, donnees: Any?) {
    var vues = 0
    val parents = mutableSetOf<String>()
    fun visiter(id: String, profondeur: Int, base: A2uiDataPath) {
        require(profondeur <= 16 && ++vues <= 128 && parents.add(id))
        val composant = parId.getValue(id)
        require(composant.type != "List" || profondeur == 1)
        val p = composant.properties
        val enfants = p["children"]
        val fixes = listOfNotNull(p["child"], p["trigger"], p["content"]) +
            (p["tabs"] as? List<*>).orEmpty().map { (it as? Map<*, *>)?.get("child") } +
            (enfants as? List<*>).orEmpty()
        require(fixes.distinct().size == fixes.size)
        fixes.forEach { visiter(it as String, profondeur + 1, base) }
        if (enfants is Map<*, *>) {
            val chemin = base / (enfants["path"] as String)
            val liste = donnees.valeur(chemin) as? List<*>
            liste?.indices?.forEach {
                visiter(
                    enfants["componentId"] as String,
                    profondeur + 1,
                    chemin / it.toString()
                )
            }
        }
        parents.remove(id)
    }
    visiter("root", 1, A2uiDataPath("/"))
}

internal fun Any?.valeur(chemin: A2uiDataPath): Any? = chemin.segments.fold(this, ::element)

internal fun Any?.contient(chemin: A2uiDataPath): Boolean {
    val cle = chemin.segments.lastOrNull() ?: return false
    return when (val parent = chemin.segments.dropLast(1).fold(this, ::element)) {
        is Map<*, *> -> parent.containsKey(cle)
        is List<*> -> cle.toIntOrNull()?.let { it in parent.indices } == true
        else -> false
    }
}

private fun element(courant: Any?, cle: String): Any? = when (courant) {
    is Map<*, *> -> courant[cle]
    is List<*> -> cle.toIntOrNull()?.let(courant::getOrNull)
    else -> null
}
