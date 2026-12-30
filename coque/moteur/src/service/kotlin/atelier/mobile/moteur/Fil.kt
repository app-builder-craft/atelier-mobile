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
import io.ktor.utils.io.toByteArray
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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
            connectTimeoutMillis = 15_000
            socketTimeoutMillis = 15_000
        }
    }
    private val verrou = Mutex()
    private var connexion = conservation?.lire()
    private val vue = MutableStateFlow(connexion?.vue)
    private val generationConnectee = MutableStateFlow(if (connexion != null) 0L else null)
    private val limite = MutableStateFlow(connexion?.let { echeance(1) })
    private val relecture = Mutex()
    private val suivi = intervalle?.let { SuiviSession(http, it, generationConnectee, ::jetonPour) }
    private val progression = MutableStateFlow<EtapeConnexion?>(null)
    private val suspendue = MutableStateFlow(false)
    val session = vue.asStateFlow()
    val etape = progression.asStateFlow()
    val sessionSuspendue = suspendue.asStateFlow()
    private var defi: Defi? = null
    private var generation = 0L

    val connecte get() = generationConnectee.value != null

    fun peut(droit: D) = progression.value == null && limite.value?.hasPassedNow() != true &&
        vue.value?.autorise(setOf(droit)) == true

    fun permetPage(chemin: String, requis: Set<D>) =
        progression.value == null && limite.value?.hasPassedNow() != true &&
            vue.value?.permetPage(chemin, requis) == true

    suspend fun <T> actualiser(lire: suspend () -> T): T = relecture.withLock { lire() }

    suspend fun suivre(reseaux: Flow<Boolean>, signal: String?, lire: suspend () -> Unit) =
        coroutineScope {
            val cycle = requireNotNull(suivi)
            launch {
                limite.collectLatest { expire ->
                    if (expire != null) {
                        delay(-expire.elapsedNow())
                        verrou.withLock {
                            if (limite.value == expire) {
                                suspendue.value = true
                                vue.value = null
                            }
                        }
                    }
                }
            }
            cycle.suivre(reseaux, signal, lire)
        }

    private suspend fun jetonPour(id: Long): String? = verrou.withLock {
        connexion?.jeton.takeIf { generation == id }
    }

    private fun echeance(periodes: Int) = intervalle?.let {
        TimeSource.Monotonic.markNow() + (it * periodes).seconds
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
        limite.value = nouvelle?.let { echeance(2) }
        vue.value = nouvelle?.vue
        suspendue.value = false
        generationConnectee.value = generation.takeIf { nouvelle != null }
    }

    suspend fun <T, M> sortir(action: suspend () -> ResultatAppel<T, M>): ResultatAppel<T, M> =
        CoroutineScope(http.coroutineContext + Dispatchers.IO).async {
            withTimeoutOrNull(15_000) { action() } ?: ResultatAppel.Injoignable
        }.await()

    suspend fun <T, M> appel(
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
                if (!fermer && !action.actualisation &&
                    (etapeCourante != action.etape || limite.value?.hasPassedNow() == true)
                ) {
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
                    method = HttpMethod.parse(verbe)
                    envoi?.let { bearerAuth(it.jeton) }
                    if (validateur != null) header(HttpHeaders.IfNoneMatch, validateur)
                    if (action.actualisation && intervalle != null) {
                        timeout { requestTimeoutMillis = intervalle.coerceAtMost(5L) * 1_000 }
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
                    statut == 304 -> {
                        limite.value = echeance(2)
                        vue.value = connexion?.vue
                        suspendue.value = false
                    }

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
                        if (connexion?.etapes?.firstOrNull() == action.etape) {
                            remplacer(
                                if (action.reconnecter) null else connexion?.sansPremiereEtape(),
                                memeSession = !action.reconnecter
                            )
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
