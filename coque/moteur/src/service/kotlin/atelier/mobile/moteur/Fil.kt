package atelier.mobile.moteur

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.sse.SSE
import io.ktor.client.plugins.timeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.ParametersBuilder
import io.ktor.http.content.OutgoingContent
import io.ktor.http.contentType
import io.ktor.util.AttributeKey
import io.ktor.utils.io.toByteArray
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val DELAI_HTTP_MILLIS = 15_000L

private val operationAtelier = AttributeKey<String>("atelier.operation")

internal class Fil<P, D>(
    moteur: HttpClientEngine,
    private val conservation: Conservation<P, D>?,
    private val intervalle: Long? = null
) {
    private val http = HttpClient(moteur) {
        followRedirects = false
        expectSuccess = false
        install(SSE) { showCommentEvents() }
        install(HttpTimeout) {
            connectTimeoutMillis = DELAI_HTTP_MILLIS
            socketTimeoutMillis = DELAI_HTTP_MILLIS
        }
    }
    private val verrou = Mutex()
    private var connexion = conservation?.lire()
    private val vue = MutableStateFlow(connexion?.vue)
    private val generationConnectee = MutableStateFlow(if (connexion != null) 0L else null)
    private val relecture = Mutex()
    private val suivi = intervalle?.let {
        SuiviSession(http, it, generationConnectee, ::jetonPour, ::invalider)
    }
    private val progression = MutableStateFlow<EtapeConnexion?>(null)
    val session = vue.asStateFlow()
    val etape = progression.asStateFlow()
    private var defi: Defi? = null
    private var generation = 0L

    val connecte get() = generationConnectee.value != null

    fun peut(droit: D) = progression.value == null &&
        vue.value?.autorise(setOf(droit)) == true

    fun permetPage(chemin: String, requis: Set<D>) = progression.value == null &&
        vue.value?.permetPage(chemin, requis) == true

    suspend fun <T> actualiser(lire: suspend () -> T): T = relecture.withLock { lire() }

    suspend fun suivre(reseaux: Flow<Boolean>, signal: String?, lire: suspend () -> Unit) =
        requireNotNull(suivi).suivre(reseaux, signal, lire)

    private suspend fun jetonPour(id: Long): String? = verrou.withLock {
        connexion?.jeton.takeIf { generation == id }
    }

    suspend fun invalider(id: Long) = verrou.withLock {
        if (generation == id) remplacer(null)
    }

    fun fermer() = http.close()

    suspend fun oublier() = verrou.withLock { remplacer(null) }

    private suspend fun remplacer(
        nouvelle: Connexion<P, D>?,
        attente: Defi? = null,
        memeSession: Boolean = false
    ) {
        if (conservation == null) {
            publier(nouvelle, attente, memeSession)
        } else {
            withContext(Dispatchers.IO + NonCancellable) {
                conservation.enregistrer(nouvelle)
                publier(nouvelle, attente, memeSession)
            }
        }
    }

    private fun publier(nouvelle: Connexion<P, D>?, attente: Defi?, memeSession: Boolean) {
        connexion = nouvelle
        defi = attente
        if (!memeSession) generation++
        progression.value =
            attente?.vue ?: nouvelle?.etapes?.firstOrNull()?.let(EtapeConnexion::Obligation)
        vue.value = nouvelle?.vue
        generationConnectee.value = generation.takeIf { nouvelle != null }
    }

    suspend fun <T, M> sortir(action: suspend () -> ResultatAppel<T, M>): ResultatAppel<T, M> =
        CoroutineScope(http.coroutineContext + Dispatchers.IO).async {
            withTimeoutOrNull(15_000) { action() } ?: ResultatAppel.Injoignable
        }.await()

    suspend fun <T, M> appel(
        operation: String,
        verbe: String,
        chemin: () -> String,
        requis: Set<D>?,
        fermer: Boolean,
        sansMotif: M,
        motiver: (Int, String) -> M,
        adresse: String,
        action: ActionSession = ActionSession(),
        corpsSucces: (Int) -> Boolean = { true },
        preparer: (
            String?
        ) -> Pair<ParametersBuilder.() -> Unit, OutgoingContent?> = { Pair({}, null) },
        decoder: (Reponse<P, D>) -> T
    ): ResultatAppel<T, M> {
        var reference: String? = null
        val (sessionAuDepart, depart) = verrou.withLock {
            val avant = connexion
            if (fermer) remplacer(null)
            if (action.defi) {
                val attente = defi ?: return ResultatAppel.SessionFermee
                if (!attente.valide()) {
                    remplacer(null)
                    return ResultatAppel.SessionFermee
                }
                if (action.renvoi && !attente.peutRenvoyer()) return ResultatAppel.RequeteInvalide
                reference = attente.reference
            }
            if (requis != null) {
                if (avant == null) return ResultatAppel.SessionFermee
                val etapeCourante = avant.etapes.firstOrNull()
                if (!fermer && !action.actualisation && etapeCourante != action.etape) {
                    return ResultatAppel.SessionFermee
                }
                if (!avant.vue.autorise(requis)) {
                    suivi?.demander()
                    return ResultatAppel.DroitManquant
                }
            }
            avant to generation
        }
        val lieSession = !fermer && (requis != null || action.ouverture || action.defi)
        val envoi = if (requis == null) null else sessionAuDepart
        var attendu = depart
        var statut: Int? = null
        val validateur = envoi?.etag.takeIf { action.conditionnelle }
        var etag: String? = null
        var reponse: Reponse<P, D>? = null
        val secrets = listOfNotNull(sessionAuDepart?.jeton, reference)
        val resultat = try {
            val destination = adresse + chemin()
            val (query, corps) = preparer(reference)
            try {
                http.prepareRequest(destination) {
                    attributes.put(operationAtelier, operation)
                    method = HttpMethod.parse(verbe)
                    envoi?.let { bearerAuth(it.jeton) }
                    if (validateur != null) header(HttpHeaders.IfNoneMatch, validateur)
                    if (action.actualisation && intervalle != null) {
                        timeout { requestTimeoutMillis = DELAI_HTTP_MILLIS }
                    }
                    url.encodedParameters.query()
                    if (corps != null) setBody(corps)
                }.execute { rep ->
                    val code = rep.status.value
                    statut = code
                    val encoreCourante = !lieSession || verrou.withLock {
                        if (generation != attendu) return@withLock false
                        if ((code == 401 && envoi != null && !fermer) ||
                            code == action.expiration
                        ) {
                            remplacer(null)
                            attendu = generation
                        }
                        true
                    }
                    if (!encoreCourante) return@execute ResultatAppel.SessionFermee
                    if (action.actualisation && code != 200 && code != 304 && code !in 400..599) {
                        return@execute ResultatAppel.HorsContrat(code)
                    }
                    if (envoi != null && action.conditionnelle) {
                        etag = rep.headers[HttpHeaders.ETag]?.takeIf { etagValide(it, envoi.jeton) }
                    }
                    val lireCorps = code in 400..599 || (code in 200..299 && corpsSucces(code))
                    val octets = if (lireCorps) rep.bodyAsChannel().toByteArray() else byteArrayOf()
                    val lue = Reponse<P, D>(
                        code,
                        if (lireCorps) rep.contentType()?.withoutParameters()?.toString() else null,
                        octets,
                        rep.headers[HttpHeaders.ContentDisposition],
                        secrets,
                        envoi?.jeton
                    )
                    reponse = lue
                    when (code) {
                        304 -> when {
                            !action.conditionnelle -> ResultatAppel.Injoignable

                            validateur != null && validateur == etag -> ResultatAppel.Succes(
                                decoder(lue)
                            )

                            else -> ResultatAppel.HorsContrat(code)
                        }

                        in 400..599 -> {
                            if (code == 429 &&
                                action.attente != null
                            ) {
                                lue.lireDelai(action.attente)
                            }
                            lue.refus(sansMotif, motiver)
                        }

                        in 200..299 -> try {
                            ResultatAppel.Succes(decoder(lue))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            ResultatAppel.HorsContrat(code)
                        }

                        else -> ResultatAppel.Injoignable
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                indisponible(statut, sansMotif)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ResultatAppel.RequeteInvalide
        }
        if (!lieSession) return resultat
        return verrou.withLock {
            if (generation != attendu) return@withLock ResultatAppel.SessionFermee
            if (statut == 403 && envoi != null && !action.actualisation) suivi?.demander()
            if (resultat is ResultatAppel.Succes) {
                val lue = reponse
                val ouverture = lue?.ouverture
                when {
                    ouverture != null && action.actualisation -> remplacer(
                        Connexion(
                            ouverture.jeton,
                            ouverture.vue,
                            if (action.conditionnelle) {
                                ouverture.etapes
                            } else {
                                connexion?.etapes.orEmpty()
                            },
                            etag
                        ),
                        memeSession =
                            action.actualisation && lue.ouverture?.jeton == connexion?.jeton
                    )

                    ouverture != null -> remplacer(ouverture)

                    lue?.defi != null -> remplacer(null, lue.defi)

                    lue?.terminee == true -> {
                        if (action.reconnecter) {
                            remplacer(null)
                        } else if (connexion?.etapes?.firstOrNull() == action.etape) {
                            remplacer(connexion?.sansPremiereEtape(), memeSession = true)
                        }
                    }
                }
            }
            reponse?.delai?.let { secondes ->
                defi?.let { remplacer(null, it.avecDelai(secondes)) }
            }
            resultat
        }
    }

    private fun <M> indisponible(code: Int?, sansMotif: M) = if (code != null && code in 400..599) {
        ResultatAppel.Refus(code, sansMotif)
    } else {
        ResultatAppel.Injoignable
    }
}
