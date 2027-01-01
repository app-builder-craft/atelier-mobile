package atelier.mobile.pages

import android.graphics.Bitmap
import android.graphics.ImageDecoder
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
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun decoderImage(octets: ByteArray, fit: ContentScale, cible: Size): Bitmap? = try {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(octets))) {
            decodeur,
            info,
            _
        ->
        val w = info.size.width
        val h = info.size.height
        require(info.mimeType == "image/png" && w in 1..2048 && h in 1..2048 && w * h <= 2_097_152)
        val echelle = fit.computeScaleFactor(Size(w.toFloat(), h.toFloat()), cible)
        val facteur = minOf(1f, maxOf(echelle.scaleX, echelle.scaleY))
        decodeur.setTargetSize(
            (w * facteur).roundToInt().coerceAtLeast(1),
            (h * facteur).roundToInt().coerceAtLeast(1)
        )
    }
} catch (_: IOException) {
    null
} catch (_: IllegalArgumentException) {
    null
}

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
            value = withContext(Dispatchers.IO) { decoderImage(octets, fit, cible) }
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
