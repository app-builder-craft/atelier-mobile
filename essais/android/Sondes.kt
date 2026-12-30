package atelier.mobile.android

import android.content.Context
import android.security.NetworkSecurityPolicy
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

suspend fun politiqueTemoin(port: Int): String = withContext(Dispatchers.IO) {
    val politique = NetworkSecurityPolicy.getInstance()
    val local = politique.isCleartextTrafficPermitted("10.0.2.2")
    val public = politique.isCleartextTrafficPermitted("example.test")
    val connexion = URL("http://10.0.2.2:$port/politique").openConnection() as HttpURLConnection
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
