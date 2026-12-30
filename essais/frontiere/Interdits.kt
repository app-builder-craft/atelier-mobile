// Les anciennes API Android doivent elles aussi atteindre le contrôle du bytecode.
@file:Suppress("DEPRECATION")

package atelier.mobile.interfaceui

import android.app.DownloadManager
import android.content.ContentProviderClient
import android.content.ContentResolver
import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.graphics.BitmapFactory
import android.graphics.drawable.Drawable
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.SoundPool
import android.net.ConnectivityManager
import android.net.DnsResolver
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.Network
import android.net.Uri
import android.net.http.HttpEngine
import android.os.Environment
import android.system.Os
import android.system.OsConstants
import android.webkit.WebView
import android.widget.ImageView
import android.widget.VideoView
import androidx.activity.ComponentActivity
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FileReader
import java.io.FileWriter
import java.io.RandomAccessFile
import java.net.URL
import java.nio.channels.SocketChannel
import java.nio.file.Paths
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
}

fun fichiers(contexte: ComponentActivity, chemin: String) {
    Os.stat(chemin) // interdit
    check(OsConstants.O_RDONLY.toString().isNotEmpty()) // interdit
    File(chemin) // interdit
    FileInputStream(chemin) // interdit
    FileOutputStream(chemin) // interdit
    FileReader(chemin) // interdit
    FileWriter(chemin) // interdit
    RandomAccessFile(chemin, "r") // interdit
    Paths.get(chemin) // interdit
    Environment.getExternalStorageDirectory() // interdit
    contexte.applicationInfo.dataDir // interdit
    contexte.applicationInfo.deviceProtectedDataDir // interdit
    contexte.filesDir // interdit
    contexte.noBackupFilesDir // interdit
    contexte.dataDir // interdit
    contexte.cacheDir // interdit
    contexte.codeCacheDir // interdit
    contexte.getDir("fictif", Context.MODE_PRIVATE) // interdit
    contexte.getExternalFilesDir(null) // interdit
    contexte.getExternalFilesDirs(null) // interdit
    contexte.externalCacheDir // interdit
    contexte.externalCacheDirs // interdit
    contexte.externalMediaDirs // interdit
    contexte.obbDir // interdit
    contexte.obbDirs // interdit
    contexte.getFileStreamPath(chemin) // interdit
    contexte.fileList() // interdit
    contexte.deleteFile(chemin) // interdit
    contexte.openFileInput(chemin) // interdit
    contexte.openFileOutput(chemin, Context.MODE_PRIVATE) // interdit
}

fun preferences(contexte: Context, autres: Context, preferences: SharedPreferences, edition: SharedPreferences.Editor) {
    preferences.contains("fictif") // interdit
    edition.clear() // interdit
    contexte.getSharedPreferences("fictif", Context.MODE_PRIVATE) // interdit
    contexte.deleteSharedPreferences("fictif") // interdit
    contexte.moveSharedPreferencesFrom(autres, "fictif") // interdit
}

fun bases(contexte: Context, autres: Context, chemin: String) {
    SQLiteDatabase.openDatabase(chemin, null, SQLiteDatabase.OPEN_READONLY) // interdit
    contexte.getDatabasePath("fictive.db") // interdit
    contexte.databaseList() // interdit
    contexte.deleteDatabase("fictive.db") // interdit
    contexte.moveDatabaseFrom(autres, "fictive.db") // interdit
    contexte.openOrCreateDatabase("fictive.db", Context.MODE_PRIVATE, null) // interdit
    contexte.openOrCreateDatabase("fictive.db", Context.MODE_PRIVATE, null, null) // interdit
}

fun contenus(contexte: Context, resolv: ContentResolver, client: ContentProviderClient, uri: Uri) {
    contexte.contentResolver // interdit
    resolv.openInputStream(uri) // interdit
    client.getType(uri) // interdit
}

fun images(image: ImageView, chemin: String, uri: Uri) {
    BitmapFactory.decodeFile(chemin) // interdit
    BitmapFactory.decodeFile(chemin, null) // interdit
    Drawable.createFromPath(chemin) // interdit
    image.setImageURI(uri) // interdit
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
    lecteur.addTimedTextSource(chemin, "application/x-subrip") // interdit
    lecteur.addTimedTextSource(contexte, uri, "application/x-subrip") // interdit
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

fun son(lecteur: SoundPool, chemin: String) {
    lecteur.load(chemin, 1) // interdit
}

fun xml(lecteur: DocumentBuilder, cheminOuUrl: String) {
    lecteur.parse(cheminOuUrl) // interdit
}
