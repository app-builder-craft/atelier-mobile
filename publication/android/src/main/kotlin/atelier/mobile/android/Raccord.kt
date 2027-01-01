package atelier.mobile.android

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import atelier.mobile.moteur.StockageSession
import io.ktor.client.engine.HttpClientEngine
import java.net.URI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val cycle = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

/** Utilisé par le raccord fabriqué pour l’application. */
object Raccord {
    fun langueAffichee(contexte: Context): String {
        val info = contexte.packageManager.getApplicationInfo(
            contexte.packageName,
            PackageManager.GET_META_DATA
        )
        val ressource = info.metaData?.getInt("atelier.mobile.langue") ?: 0
        return if (ressource == 0) "fr" else contexte.getString(ressource)
    }

    fun <T> creer(
        contexte: Context,
        adresses: Map<String, String>,
        appareil: Boolean,
        pages: Boolean,
        fabrique: (HttpClientEngine, Map<String, String>, StockageSession?) -> T
    ): T {
        val hotes = adresses.values.map { URI(it).host }.toSet()
        val stockage = SessionChiffree(contexte.noBackupFilesDir)
        if (!appareil) stockage.effacer()
        val agent = if (pages) {
            val paquet = contexte.packageName
            val version = contexte.packageManager.getPackageInfo(paquet, 0).longVersionCode
            "$paquet/$version"
        } else {
            null
        }
        return fabrique(transportHttp(hotes, agent), adresses, stockage.takeIf { appareil })
    }

    fun suivre(
        contexte: Context,
        vivante: Boolean,
        relisible: Boolean,
        reprendre: suspend () -> Unit,
        suivre: suspend (Flow<Boolean>) -> Unit
    ) {
        if (!vivante) {
            cycle.launch(Dispatchers.IO) { reprendre() }
        }
        if (!relisible) return
        cycle.launch {
            val reseau = requireNotNull(contexte.getSystemService(ConnectivityManager::class.java))
            ProcessLifecycleOwner.get().repeatOnLifecycle(Lifecycle.State.STARTED) {
                withContext(Dispatchers.IO) { suivre(reseau.reseauxSession()) }
            }
        }
    }
}
