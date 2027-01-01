// Les anciennes API Android doivent elles aussi atteindre le contrôle du bytecode.
@file:Suppress("DEPRECATION")

package atelier.mobile.interfaceui

import android.app.DownloadManager
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.ConnectivityManager
import android.net.DnsResolver
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.Network
import android.net.Uri
import android.net.http.HttpEngine
import android.system.Os
import android.system.OsConstants
import android.webkit.WebView
import android.widget.VideoView
import java.net.URL
import java.nio.channels.SocketChannel
import java.security.KeyStore
import javax.net.SocketFactory
import javax.xml.parsers.DocumentBuilder

fun reseau(contexte: Context, gestionnaire: ConnectivityManager, reseau: Network, url: String) {
    check(URL(url).readText().isNotEmpty()) // interdit
    SocketFactory.getDefault().createSocket() // interdit
    SocketChannel.open() // interdit
    gestionnaire.bindProcessToNetwork(null) // interdit
    DnsResolver.getInstance() // interdit
    LocalServerSocket("fictif") // interdit
    LocalSocket() // interdit
    reseau.getAllByName("example.invalid") // interdit
    HttpEngine.Builder(contexte) // interdit
    contexte.getSystemService(DownloadManager::class.java)?.enqueue(DownloadManager.Request(Uri.parse(url))) // interdit
    WebView(contexte) // interdit
    Os.socket(OsConstants.AF_INET, OsConstants.SOCK_STREAM, 0) // interdit
}

fun cle(trousseau: KeyStore) {
    trousseau.getKey("fictive", null) // interdit
    trousseau.getEntry("fictive", null) // interdit
}

fun video(lecteur: VideoView, chemin: String, uri: Uri) {
    lecteur.setVideoPath(chemin) // interdit
    lecteur.setVideoURI(uri) // interdit
    lecteur.setVideoURI(uri, emptyMap()) // interdit
}

fun lecture(contexte: Context, lecteur: MediaPlayer, chemin: String, uri: Uri) {
    MediaPlayer.create(contexte, uri) // interdit
    MediaPlayer.create(contexte, uri, null) // interdit
    MediaPlayer.create(contexte, uri, null, null, 0) // interdit
    lecteur.setDataSource(chemin) // interdit
    lecteur.setDataSource(contexte, uri) // interdit
    lecteur.setDataSource(contexte, uri, emptyMap()) // interdit
    lecteur.setDataSource(contexte, uri, emptyMap(), emptyList()) // interdit
}

fun extraction(contexte: Context, lecteur: MediaExtractor, chemin: String, uri: Uri) {
    lecteur.setDataSource(chemin) // interdit
    lecteur.setDataSource(chemin, emptyMap()) // interdit
    lecteur.setDataSource(contexte, uri, emptyMap()) // interdit
}

fun metadonnees(contexte: Context, lecteur: MediaMetadataRetriever, chemin: String, uri: Uri) {
    lecteur.setDataSource(chemin) // interdit
    lecteur.setDataSource(chemin, emptyMap()) // interdit
    lecteur.setDataSource(contexte, uri) // interdit
}

fun xml(lecteur: DocumentBuilder, cheminOuUrl: String) {
    lecteur.parse(cheminOuUrl) // interdit
}
