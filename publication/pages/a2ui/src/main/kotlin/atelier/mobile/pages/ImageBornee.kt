package atelier.mobile.pages

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import atelier.mobile.pages.communes.decoderPng
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ImageBornee(
    url: String,
    description: String?,
    fit: ContentScale,
    modifier: Modifier,
    lire: suspend () -> ByteArray?
) {
    if (description.isNullOrBlank()) return
    BoxWithConstraints(modifier) {
        val cible =
            Size(
                constraints.maxWidth.coerceIn(1, 2048).toFloat(),
                constraints.maxHeight.coerceIn(1, 2048).toFloat()
            )
        val bitmap by produceState<Bitmap?>(null, url, cible, fit) {
            val octets = lire() ?: return@produceState
            value = withContext(Dispatchers.IO) { decoderPng(octets, fit, cible) }
        }
        val image = bitmap
        if (image != null) {
            Image(image.asImageBitmap(), description, contentScale = fit)
        } else {
            Text(
                description,
                Modifier.fillMaxSize(),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
