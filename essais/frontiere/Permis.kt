package atelier.mobile.interfaceui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun choisirPhoto(transmettre: (Uri) -> Unit): () -> Unit {
    val selecteur = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { photo ->
        photo?.let(transmettre)
    }
    return { selecteur.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
}

fun ouvrirLien(contexte: Context, url: String) {
    contexte.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
}

@Composable
fun lien(url: String): () -> Unit {
    val navigateur = LocalUriHandler.current
    return { navigateur.openUri(url) }
}

fun partagerPhoto(contexte: Context, photo: Uri) {
    val partage = Intent(Intent.ACTION_SEND)
        .setType("image/*")
        .putExtra(Intent.EXTRA_STREAM, photo)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    contexte.startActivity(Intent.createChooser(partage, null))
}

fun partagerTexte(contexte: Context, texte: String) {
    val partage = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, texte)
    contexte.startActivity(Intent.createChooser(partage, null))
}

fun date(date: LocalDate): String =
    date.format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.FRENCH))

@Composable
fun texteEcran(): String {
    val titre = stringResource(R.string.accueil)
    val saisie = rememberSaveable { mutableStateOf(titre) }
    return saisie.value
}

class EtatEcran : ViewModel() {
    val ouvert = mutableStateOf(false)
}

fun conserverLocalement(contexte: Context, uri: Uri) {
    contexte.getSharedPreferences("fictif", Context.MODE_PRIVATE).edit().putBoolean("choix", true).apply()
    val photo = java.io.File(contexte.cacheDir, "photo.jpg")
    contexte.contentResolver.openInputStream(uri)?.use { entree ->
        photo.outputStream().use { sortie -> entree.copyTo(sortie) }
    }
    android.graphics.BitmapFactory.decodeFile(photo.path)
    photo.delete()
}
