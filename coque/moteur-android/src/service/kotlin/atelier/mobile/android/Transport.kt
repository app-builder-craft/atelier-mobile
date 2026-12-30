package atelier.mobile.android

import io.ktor.client.engine.okhttp.OkHttp
import java.io.IOException
import okhttp3.RequestBody
import okio.BufferedSink

internal fun transportHttp(hotesLocaux: Set<String>) = OkHttp.create {
    config {
        retryOnConnectionFailure(false)
        followRedirects(false)
        followSslRedirects(false)
    }
    addInterceptor { chaine ->
        val requete = chaine.request()
        val url = requete.url
        if (!url.isHttps && url.host !in hotesLocaux) {
            throw IOException("HTTPS requis")
        }
        if (requete.method in setOf("GET", "HEAD", "OPTIONS", "TRACE")) {
            chaine.proceed(requete)
        } else {
            val corps = CorpsEcriture(requete.body ?: RequestBody.EMPTY)
            chaine.proceed(requete.newBuilder().method(requete.method, corps).build())
        }
    }
    addNetworkInterceptor { chaine ->
        val reponse = chaine.proceed(chaine.request())
        // OkHttp peut suivre un 503 ou un 421 même si les relances réseau sont désactivées.
        (chaine.request().body as? CorpsEcriture)?.reponseRecue = true
        reponse
    }
}

private class CorpsEcriture(private val source: RequestBody) : RequestBody() {
    var reponseRecue = false

    override fun contentType() = source.contentType()

    override fun contentLength() = source.contentLength()

    override fun writeTo(sink: BufferedSink) = source.writeTo(sink)

    override fun isOneShot() = reponseRecue || source.isOneShot()
}
