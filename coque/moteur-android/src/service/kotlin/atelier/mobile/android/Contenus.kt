package atelier.mobile.android

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import atelier.mobile.moteur.Fichier
import atelier.mobile.moteur.PieceJointe
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val LIMITE_PHOTO = 10 * 1024 * 1024L

/** Prépare une pièce à ouvrir au moment de l'envoi. Une photo inaccessible lors de la préparation donne null. */
suspend fun Context.lirePhoto(uri: Uri): PieceJointe? = withContext(Dispatchers.IO) {
    if (uri.scheme != "content") return@withContext null
    runCatching {
        val contenus = contentResolver
        val type =
            contenus.getType(uri)?.takeIf { it.startsWith("image/") } ?: return@runCatching null
        val colonnes = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val nom = contenus.query(uri, colonnes, null, null, null)?.use { resultat ->
            if (!resultat.moveToFirst()) return@use null
            val taille = resultat.getColumnIndex(OpenableColumns.SIZE)
            require(
                taille < 0 || resultat.isNull(taille) || resultat.getLong(taille) <= LIMITE_PHOTO
            )
            val libelle = resultat.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (libelle < 0) null else resultat.getString(libelle)
        }?.map { if (it.isISOControl() || it in "\"\\/") '_' else it }
            ?.joinToString("")?.take(160)?.takeIf { it.isNotBlank() } ?: "photo"
        PieceJointe.depuisFlux(nom, type) {
            FluxBorne(contenus.openInputStream(uri) ?: throw IOException("Photo inaccessible"))
        }
    }.getOrNull()
}

suspend fun Context.enregistrerFichier(destination: Uri, fichier: Fichier): Boolean =
    withContext(Dispatchers.IO) {
        if (destination.scheme != "content") return@withContext false
        runCatching {
            contentResolver.openOutputStream(destination, "wt")?.use { it.write(fichier.octets) } !=
                null
        }.getOrDefault(false)
    }

private class FluxBorne(source: InputStream) : FilterInputStream(source) {
    private var reste = LIMITE_PHOTO

    override fun read(): Int = super.read().also { if (it >= 0) compter(1) }

    override fun read(tampon: ByteArray, debut: Int, taille: Int): Int =
        super.read(tampon, debut, minOf(taille.toLong(), reste + 1).toInt()).also {
            if (it > 0) compter(it)
        }

    private fun compter(taille: Int) {
        reste -= taille
        if (reste < 0) throw IOException("Photo trop grande")
    }
}
