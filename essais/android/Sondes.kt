package atelier.mobile.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.NetworkSecurityPolicy
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

suspend fun Context.politiqueTemoin(port: Int): String = withContext(Dispatchers.IO) {
    if (Build.VERSION.SDK_INT >= 37) {
        val permission = checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK)
        check(permission == PackageManager.PERMISSION_DENIED) {
            "La sonde doit s’exécuter sans accès au réseau local."
        }
    }
    val politique = NetworkSecurityPolicy.getInstance()
    val local = politique.isCleartextTrafficPermitted("127.0.0.1")
    // Une règle sur 127.0.0.1 annule l’autorisation implicite d’Android 17 pour toute la boucle locale.
    val public = listOf("example.test", "localhost", "ip6-localhost").any {
        politique.isCleartextTrafficPermitted(it)
    }
    val connexion = URL("http://127.0.0.1:$port/politique").openConnection() as HttpURLConnection
    val statut = try {
        connexion.connectTimeout = 2000
        connexion.readTimeout = 2000
        connexion.responseCode.toString()
    } catch (_: IOException) {
        "bloque"
    } finally {
        connexion.disconnect()
    }
    "$local:$public:$statut"
}

suspend fun Context.incidentTemoin(action: String) = withContext(Dispatchers.IO) {
    val empreinte = noBackupFilesDir.resolve("session.v1")
    check(empreinte.isFile)
    val contenu = empreinte.readBytes().decodeToString()
    check("Mina" !in contenu && "jeton-invente-m3b" !in contenu && "modifier" !in contenu)
    if (action == "cle-perdue") {
        KeyStore.getInstance("AndroidKeyStore").apply {
            load(null)
            check(containsAlias("atelier.mobile.session"))
            deleteEntry("atelier.mobile.session")
        }
    } else {
        empreinte.writeText("contenu illisible")
    }
}
