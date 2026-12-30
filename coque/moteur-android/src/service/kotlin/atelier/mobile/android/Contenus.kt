package atelier.mobile.android

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import atelier.mobile.moteur.Fichier
import atelier.mobile.moteur.PieceJointe
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Prépare un contenu choisi par la personne et l'ouvre au moment de l'envoi. */
suspend fun Context.lireFichier(uri: Uri): PieceJointe? = withContext(Dispatchers.IO) {
    if (uri.scheme != "content") return@withContext null
    runCatching {
        val contenus = contentResolver
        val type = contenus.getType(uri) ?: "application/octet-stream"
        val colonnes = arrayOf(OpenableColumns.DISPLAY_NAME)
        val nom = contenus.query(uri, colonnes, null, null, null)?.use { resultat ->
            if (!resultat.moveToFirst()) return@use null
            val libelle = resultat.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (libelle < 0) null else resultat.getString(libelle)
        }?.map { if (it.isISOControl() || it in "\"\\/") '_' else it }
            ?.joinToString("")?.take(160)?.takeIf { it.isNotBlank() } ?: "fichier"
        PieceJointe.depuisFlux(nom, type) {
            contenus.openInputStream(uri) ?: throw IOException("Fichier inaccessible")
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
