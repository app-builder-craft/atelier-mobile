package atelier.mobile.pages.communes

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.roundToInt

fun decoderPng(
    octets: ByteArray,
    fit: ContentScale = ContentScale.Fit,
    cible: Size = Size(2048f, 2048f)
): Bitmap? = try {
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
