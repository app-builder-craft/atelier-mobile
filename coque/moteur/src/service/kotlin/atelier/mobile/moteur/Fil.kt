package atelier.mobile.moteur

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.TextContent
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

internal class Fil<P, D>(moteur: HttpClientEngine, private val base: String) {
    private val http = HttpClient(moteur) {
        followRedirects = false
        expectSuccess = false
    }
    private val verrou = Mutex()
    private val vue = MutableStateFlow<SessionActive<P, D>?>(null)
    val session = vue.asStateFlow()
    private var connexion: Connexion<P, D>? = null
    private var generation = 0L

    fun peut(droit: D) = vue.value?.autorise(setOf(droit)) == true

    fun fermer() = http.close()

    // Sous verrou : une arrivée, un départ ou une révocation change l’identité,
    // même si le serveur a réémis exactement le même jeton.
    private fun remplacer(nouvelle: Connexion<P, D>?) {
        connexion = nouvelle
        generation++
        vue.value = nouvelle?.vue
    }

    suspend fun <T, M> appel(
        verbe: String,
        chemin: String,
        requis: Set<D>?,
        fermer: Boolean,
        preparer: () -> Pair<List<Pair<String, String?>>, OutgoingContent?>,
        decoder: (Reponse<P, D>) -> ResultatAppel<T, M>
    ): ResultatAppel<T, M> {
        val (sessionAuDepart, depart) = verrou.withLock {
            val avant = connexion
            if (fermer) remplacer(null)
            if (requis != null) {
                if (avant == null) return ResultatAppel.SessionFermee
                if (!avant.vue.autorise(requis)) return ResultatAppel.DroitManquant
            }
            avant to generation
        }
        val envoi = if (requis == null) null else sessionAuDepart
        var attendu = depart
        var statut: Int? = null
        var ouverture: Connexion<P, D>? = null
        val resultat = try {
            val (query, corps) = preparer()
            try {
                withTimeoutOrNull(15_000) {
                    http.prepareRequest(base + chemin) {
                        method = HttpMethod.parse(verbe)
                        envoi?.let { bearerAuth(it.jeton) }
                        query.forEach { (cle, valeur) -> parameter(cle, valeur) }
                        if (corps != null) setBody(corps)
                    }.execute { rep ->
                        val code = rep.status.value
                        statut = code
                        val encoreCourante = verrou.withLock {
                            if (generation != attendu) return@withLock false
                            if (code == 401 && envoi != null && !fermer) {
                                remplacer(null)
                                attendu = generation
                            }
                            true
                        }
                        if (!encoreCourante) return@execute ResultatAppel.SessionFermee
                        val octets = rep.bodyAsBytes()
                        try {
                            val reponse = Reponse<P, D>(
                                code,
                                rep.contentType()?.withoutParameters()?.toString(),
                                octets,
                                sessionAuDepart?.jeton
                            )
                            decoder(reponse).also { ouverture = reponse.ouverture }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            ResultatAppel.HorsContrat(code)
                        }
                    }
                } ?: ResultatAppel.Injoignable
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ResultatAppel.Injoignable
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ResultatAppel.HorsContrat(statut)
        }
        return verrou.withLock {
            if (generation != attendu) return@withLock ResultatAppel.SessionFermee
            if (resultat is ResultatAppel.Succes) ouverture?.let(::remplacer)
            resultat
        }
    }
}

internal class Reponse<P, D>(
    val statut: Int,
    private val media: String?,
    private val corps: ByteArray,
    private val secret: String?
) {
    var ouverture: Connexion<P, D>? = null
        private set

    fun vide() = require(corps.isEmpty())

    fun json(type: String): JsonElement {
        require(media == type)
        return Json.parseToJsonElement(corps.decodeToString(throwOnInvalidSequence = true))
    }

    fun cacher(texte: String) = secret?.let { texte.replace(it, "[masqué]") } ?: texte

    fun ouvrir(connexion: Connexion<P, D>) {
        ouverture = connexion
    }
}

internal fun corpsJson(valeur: JsonElement) =
    TextContent(valeur.toString(), ContentType.Application.Json)

internal fun piece(cle: String, nom: String, octets: ByteArray): OutgoingContent {
    require(nom.matches(Regex("[a-zA-Z0-9_.-]+")))
    return MultiPartFormDataContent(
        formData {
            append(
                cle,
                octets,
                Headers.build {
                    append(HttpHeaders.ContentDisposition, "filename=\"$nom\"")
                    append(HttpHeaders.ContentType, "application/octet-stream")
                }
            )
        }
    )
}
