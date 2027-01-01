package atelier.mobile.moteur

import io.ktor.client.HttpClient
import io.ktor.client.plugins.sse.SSEClientException
import io.ktor.client.plugins.sse.sse
import io.ktor.client.plugins.timeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private val formeETag = Regex("(?:W/)?\"[!#-~]{0,256}\"")

internal fun etagValide(etag: String, jeton: String) = formeETag.matches(etag) && jeton !in etag

internal class SuiviSession(
    private val http: HttpClient,
    intervalleSecondes: Long?,
    private val identite: StateFlow<Long?>,
    private val jetonPour: suspend (Long) -> String?,
    private val invalider: suspend (Long) -> Unit,
    private val langue: StateFlow<LangueAffichee> = MutableStateFlow(LangueAffichee("fr")),
    private val pagesARelire: () -> Unit = {}
) {
    private val demandes = Channel<Unit>(Channel.CONFLATED)
    private val intervalle = intervalleSecondes?.times(1_000)

    fun demander() {
        demandes.trySend(Unit)
    }

    suspend fun suivre(reseaux: Flow<Boolean>, signal: String?, lire: suspend () -> Unit) {
        // Un changement de réseau actif redémarre le cycle, même si deux réseaux se succèdent.
        combine(reseaux, identite, langue) { enLigne, id, choix ->
            id?.takeIf { enLigne }?.let { it to choix }
        }.collectLatest { connexion ->
            val (id, choix) = connexion ?: return@collectLatest
            coroutineScope {
                demander()
                if (intervalle != null) {
                    launch {
                        delay(Random.nextLong(1, intervalle + 1))
                        while (true) {
                            demander()
                            delay(intervalle)
                        }
                    }
                }
                val relis = AtomicBoolean()
                if (signal != null) launch { ecouter(signal, id, choix.balise, relis) }
                for (demande in demandes) {
                    val signalRecu = relis.getAndSet(false)
                    lire()
                    if (signalRecu) pagesARelire()
                }
            }
        }
    }

    private suspend fun ecouter(adresse: String, id: Long, balise: String, relis: AtomicBoolean) {
        var facteur = 1L
        while (true) {
            val jeton = jetonPour(id) ?: return
            var minimum = 0L
            try {
                http.sse(adresse, request = {
                    bearerAuth(jeton)
                    header(HttpHeaders.AcceptLanguage, balise)
                    timeout { socketTimeoutMillis = 35_000 }
                }) {
                    val ouverture = TimeSource.Monotonic.markNow()
                    coroutineScope {
                        val evenements = incoming.produceIn(this)
                        try {
                            while (true) {
                                val evenement =
                                    withTimeoutOrNull(35_000) { evenements.receiveCatching() }
                                        ?.getOrNull() ?: break
                                if (ouverture.elapsedNow() >= 10.seconds &&
                                    (evenement.event == "relis" || evenement.comments != null)
                                ) {
                                    facteur = 1
                                }
                                if (evenement.event == "relis") {
                                    relis.set(true)
                                    demander()
                                }
                            }
                        } finally {
                            evenements.cancel()
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SSEClientException) {
                val reponse = e.response
                if (reponse?.status == HttpStatusCode.Unauthorized) {
                    invalider(id)
                    return
                }
                minimum = reponse?.headers?.get(HttpHeaders.RetryAfter)?.toLongOrNull()
                    ?.coerceIn(0L, Long.MAX_VALUE / 1_000)?.times(1_000) ?: 0L
            } catch (_: IOException) {
                // La relecture périodique reste active.
            }
            demander()
            val attente = Random.nextLong(500L * facteur, minOf(2_500L * facteur, 30_000L) + 1)
            delay(maxOf(attente, minimum))
            facteur = minOf(facteur * 2, 12)
        }
    }
}
