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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun dimensionsPng(octets: ByteArray): Pair<Int, Int> {
    require(octets.size in 33..limite("octetsImage"))
    val entete = ByteBuffer.wrap(octets)
    require(
        entete.long == 0x89504E470D0A1A0AuL.toLong() && entete.int == 13 &&
            entete.int == 0x49484452
    )
    val largeur = entete.int
    val hauteur = entete.int
    require(
        largeur in 1..limite("dimensionImage") && hauteur in 1..limite("dimensionImage") &&
            largeur.toLong() * hauteur <= limite("pixelsImage")
    )
    return largeur to hauteur
}

@Composable
internal fun ImageBornee(
    url: String,
    description: String?,
    fit: ContentScale,
    modifier: Modifier,
    lire: suspend () -> ByteArray?
) {
    if (!cheminImage(url) || description.isNullOrBlank()) return
    BoxWithConstraints(modifier) {
        val largeur = constraints.maxWidth.coerceIn(1, limite("dimensionImage"))
        val hauteur = constraints.maxHeight.coerceIn(1, limite("dimensionImage"))
        val bitmap by produceState<Bitmap?>(null, url, largeur, hauteur) {
            val octets = lire() ?: return@produceState
            value = withContext(Dispatchers.IO) {
                try {
                    val dimensions = dimensionsPng(octets)
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(octets))) {
                            decodeur,
                            info,
                            _
                        ->
                        val (w, h) = dimensions
                        require(
                            info.mimeType == "image/png" && info.size.width == w &&
                                info.size.height == h
                        )
                        val facteur = minOf(
                            1f,
                            fit.computeScaleFactor(
                                androidx.compose.ui.geometry.Size(w.toFloat(), h.toFloat()),
                                androidx.compose.ui.geometry.Size(
                                    largeur.toFloat(),
                                    hauteur.toFloat()
                                )
                            ).let { maxOf(it.scaleX, it.scaleY) }
                        )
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
            }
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
