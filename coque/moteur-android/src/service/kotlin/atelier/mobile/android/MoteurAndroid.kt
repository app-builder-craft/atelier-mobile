package atelier.mobile.android

import android.content.Context
import android.net.ConnectivityManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import atelier.mobile.moteur.Service
import java.net.URI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private var service: Service? = null
private val verrou = Any()
private val cycle = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

/** Un hôte peut fournir le client à utiliser pour cette application. */
interface FournisseurService {
    val service: Service?
}

/** Fournit le service commun et charge son aperçu local avant le premier écran. */
suspend fun Context.obtenirService(): Service = withContext(Dispatchers.IO) {
    (applicationContext as? FournisseurService)?.service ?: synchronized(verrou) {
        service ?: applicationContext.creerService().also { cree ->
            service = cree
            applicationContext.suivre(cree)
        }
    }
}

private fun Context.suivre(service: Service) {
    if (!Service.sessionVivante) {
        cycle.launch(Dispatchers.IO) { service.reprendreSession() }
        return
    }
    cycle.launch {
        val reseau = requireNotNull(getSystemService(ConnectivityManager::class.java))
        ProcessLifecycleOwner.get().repeatOnLifecycle(Lifecycle.State.STARTED) {
            withContext(Dispatchers.IO) { service.suivreSession(reseau.reseauxSession()) }
        }
    }
}

private fun Context.creerService(): Service {
    val adresses = BuildConfig.ADRESSES_LOCALES.split(' ').filter { it.isNotEmpty() }
        .associate { it.substringBefore('=') to it.substringAfter('=') }
    val hotesLocaux = adresses.values.map { URI(it).host }.toSet()
    val stockage = SessionChiffree(noBackupFilesDir)
    if (!Service.appareil) stockage.effacer()
    val agent = if (BuildConfig.PAGES_A2UI) {
        val version = packageManager.getPackageInfo(packageName, 0).longVersionCode
        "$packageName/$version"
    } else {
        null
    }
    return Service.raccorder(
        transportHttp(hotesLocaux, agent),
        adresses,
        stockage.takeIf {
            Service.appareil
        }
    )
}
