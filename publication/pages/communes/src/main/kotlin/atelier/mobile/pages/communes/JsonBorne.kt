package atelier.mobile.pages.communes

import android.util.JsonReader
import android.util.JsonToken

// Le parseur AndroidX et son modèle parcourent certaines valeurs récursivement.
fun bornerJson(lire: JsonReader, profondeur: Int = 0) {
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
