package atelier.mobile.android

import atelier.mobile.moteur.EnvoiNonCommence
import io.ktor.client.engine.okhttp.OkHttp
import java.io.IOException
import okhttp3.ConnectionPool
import okhttp3.RequestBody
import okio.BufferedSink

internal fun transportHttp(hotesLocaux: Set<String>, agent: String? = null) = OkHttp.create {
    val connexions = ConnectionPool()
    config {
        connectionPool(connexions)
        followRedirects(false)
        followSslRedirects(false)
    }
    addNetworkInterceptor { chaine ->
        chaine.request().tag(Envoi::class.java)?.commence = true
        chaine.proceed(chaine.request())
    }
    addInterceptor { chaine ->
        val originale = chaine.request()
        val requete = if (agent == null) {
            originale
        } else {
            originale.newBuilder().header("User-Agent", agent).build()
        }
        val url = requete.url
        if (!url.isHttps && url.host !in hotesLocaux) {
            throw IOException("HTTPS requis")
        }
        if (requete.method in setOf("GET", "HEAD", "OPTIONS", "TRACE")) {
            chaine.proceed(requete)
        } else {
            // Le service a pu fermer une connexion inactive. Une écriture ne se rejoue pas.
            connexions.evictAll()
            val corps = EnvoiUnique(requete.body ?: RequestBody.EMPTY)
            val envoi = Envoi()
            val unique = requete.newBuilder().method(requete.method, corps)
                .tag(Envoi::class.java, envoi).build()
            try {
                chaine.proceed(unique)
            } catch (e: IOException) {
                // L’intercepteur réseau précède même les en-têtes de la requête.
                if (!envoi.commence) throw EnvoiNonCommence(e)
                throw e
            }
        }
    }
}

private class Envoi(var commence: Boolean = false)

/** OkHttp peut rejouer une lecture. Une écriture part une seule fois. */
private class EnvoiUnique(private val source: RequestBody) : RequestBody() {
    override fun contentType() = source.contentType()

    override fun contentLength() = source.contentLength()

    override fun writeTo(sink: BufferedSink) = source.writeTo(sink)

    override fun isOneShot() = true
}
