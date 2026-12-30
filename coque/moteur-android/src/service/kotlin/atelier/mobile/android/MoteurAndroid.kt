package atelier.mobile.android

import android.content.Context
import atelier.mobile.moteur.Service
import io.ktor.client.engine.okhttp.OkHttp
import java.io.IOException
import java.net.URI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private var service: Service? = null
private val verrou = Any()

/** Fournit le service commun et charge son aperçu local avant le premier écran. */
suspend fun Context.obtenirService(): Service = withContext(Dispatchers.IO) {
    synchronized(verrou) {
        service ?: applicationContext.creerService().also { cree ->
            service = cree
            CoroutineScope(Dispatchers.IO).launch { cree.reprendreSession() }
        }
    }
}

private fun Context.creerService(): Service {
    val adresses = BuildConfig.ADRESSES_LOCALES.split(' ').filter { it.isNotEmpty() }
        .associate { it.substringBefore('=') to it.substringAfter('=') }
    val hotesLocaux = adresses.values.map { URI(it).host }.toSet()
    val transport = OkHttp.create {
        config {
            retryOnConnectionFailure(false)
            followRedirects(false)
            followSslRedirects(false)
        }
        addInterceptor { chaine ->
            val url = chaine.request().url
            if (!url.isHttps && url.host !in hotesLocaux) {
                throw IOException("HTTPS requis")
            }
            chaine.proceed(chaine.request())
        }
    }
    val stockage = SessionChiffree(noBackupFilesDir)
    if (!Service.appareil) stockage.effacer()
    return Service.raccorder(transport, adresses, stockage.takeIf { Service.appareil })
}
