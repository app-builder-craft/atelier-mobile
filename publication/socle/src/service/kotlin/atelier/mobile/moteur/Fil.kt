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
import io.ktor.utils.io.readBuffer
import io.ktor.utils.io.toByteArray
import java.io.IOException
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
import kotlinx.io.readByteArray

private const val DELAI_HTTP_MILLIS = 15_000L

private val operationAtelier = AttributeKey<String>("atelier.operation")

internal const val MEDIA_PAGE = "application/a2ui+json"
internal const val LIMITE_PAGE = 128 * 1024
internal const val LIMITE_REFUS_PAGE = 16 * 1024

/** Le transport a échoué avant toute tentative d’écriture de la requête. */
class EnvoiNonCommence(cause: IOException) : IOException(cause)

internal class RequetePage(
    val chemin: String,
    val identite: Long,
    val medias: Set<String> = setOf(MEDIA_PAGE),
    val limite: Int = LIMITE_PAGE,
    val nonEnvoye: () -> Unit = {}
)

internal data class LangueAffichee(val balise: String, val revision: Long = 0)

internal class Fil<P, D>(
    moteur: HttpClientEngine,
    private val conservation: Conservation<P, D>?,
    intervalle: Long? = null,
    balise: String = "fr",
    avecRelecture: Boolean = intervalle != null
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
    private val langue = MutableStateFlow(LangueAffichee(balise))
    val langueAffichee = langue.asStateFlow()
    private val langueARelire = MutableStateFlow(connexion?.let { it.langue != balise } == true)
    val actualisationLangue = langueARelire.asStateFlow()
    private val vue = MutableStateFlow(connexion?.vue?.takeUnless { langueARelire.value })
    private val generationConnectee = MutableStateFlow(if (connexion != null) 0L else null)
    private val relecture = Mutex()
    private val signalPages = MutableStateFlow(0L)
    val relirePages = signalPages.asStateFlow()
    val identite = generationConnectee.asStateFlow()
    private val suivi = if (avecRelecture) {
        SuiviSession(http, intervalle, generationConnectee, ::jetonPour, ::invalider, langue) {
            signalPages.value++
        }
    } else {
        null
    }
    private val progression = MutableStateFlow<EtapeConnexion?>(null)
    val session = vue.asStateFlow()
    val etape = progression.asStateFlow()
    private var defi: Defi? = null
    private var generation = 0L

    val connecte get() = generationConnectee.value != null

    suspend fun changerLangue(balise: String) = verrou.withLock {
        require(balise.matches(Regex("[a-z]{2,3}(-[A-Za-z0-9]{2,8})*")))
        val avant = langue.value
        if (avant.balise != balise) {
            langueARelire.value = connexion != null
            vue.value = null
            langue.value = LangueAffichee(balise, avant.revision + 1)
            connexion?.dansLangue(null)?.let { enAttente ->
                remplacer(enAttente, memeSession = true)
            }
        }
    }

    fun peut(droit: D) = progression.value == null &&
        vue.value?.autorise(setOf(droit)) == true

    fun permetPage(chemin: String, requis: Set<D>) = progression.value == null &&
        vue.value?.permetPage(chemin, requis) == true

    fun pageAutorisee(chemin: String, identite: Long) =
        chemin.length <= 256 && cheminMenu(chemin) && generationConnectee.value == identite &&
            permetPage(chemin, emptySet()) && vue.value?.permetPageDecrite(chemin) == true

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
        memeSession: Boolean = false,
        projectionFraiche: Boolean = false
    ) {
        if (conservation == null) {
            publier(nouvelle, attente, memeSession, projectionFraiche)
        } else {
            withContext(Dispatchers.IO + NonCancellable) {
                conservation.enregistrer(nouvelle)
                publier(nouvelle, attente, memeSession, projectionFraiche)
            }
        }
    }

    private fun publier(
        nouvelle: Connexion<P, D>?,
        attente: Defi?,
        memeSession: Boolean,
        projectionFraiche: Boolean
    ) {
        connexion = nouvelle
        val masque = nouvelle != null && !projectionFraiche && langueARelire.value
        defi = attente
        if (!memeSession) generation++
        progression.value =
            attente?.vue ?: nouvelle?.etapes?.firstOrNull()?.let(EtapeConnexion::Obligation)
        vue.value = nouvelle?.vue?.takeUnless { masque }
        langueARelire.value = masque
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
        page: RequetePage? = null,
        preparer: (
            String?
        ) -> Pair<ParametersBuilder.() -> Unit, OutgoingContent?> = { Pair({}, null) },
        decoder: (Reponse<P, D>) -> T
    ): ResultatAppel<T, M> {
        var reference: String? = null
        val (sessionAuDepart, depart, langueAuDepart) = verrou.withLock {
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
                if (!fermer && !action.actualisation && langueARelire.value) {
                    // La session revient dans la nouvelle langue : le droit n’est pas perdu.
                    page?.nonEnvoye?.invoke()
                    suivi?.demander()
                    return ResultatAppel.Injoignable
                }
                if (!avant.vue.autorise(requis)) {
                    suivi?.demander()
                    return ResultatAppel.DroitManquant
                }
            }
            if (page != null && !pageAutorisee(page.chemin, page.identite)) {
                return ResultatAppel.DroitManquant
            }
            Triple(avant, generation, langue.value)
        }
        val lieSession = !fermer && (requis != null || action.ouverture || action.defi)
        val envoi = if (requis == null) null else sessionAuDepart
        var attendu = depart
        var statut: Int? = null
        val validateur = envoi?.etag.takeIf { action.conditionnelle && !langueARelire.value }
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
                    header(HttpHeaders.AcceptLanguage, langueAuDepart.balise)
                    envoi?.let { bearerAuth(it.jeton) }
                    if (page != null) {
                        header(
                            HttpHeaders.Accept,
                            "${page.medias.joinToString()}, application/problem+json"
                        )
                    }
                    if (validateur != null) header(HttpHeaders.IfNoneMatch, validateur)
                    if (page != null || (action.actualisation && suivi != null)) {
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
                    val media = rep.contentType()?.withoutParameters()?.toString()
                        ?.lowercase().takeIf { lireCorps }
                    val octets = if (!lireCorps) {
                        byteArrayOf()
                    } else if (page == null) {
                        rep.bodyAsChannel().toByteArray()
                    } else {
                        val attendu = if (code ==
                            200
                        ) {
                            page.medias
                        } else {
                            setOf("application/problem+json")
                        }
                        val limite = if (code == 200) page.limite else LIMITE_REFUS_PAGE
                        if (media !in attendu) return@execute ResultatAppel.HorsContrat(code)
                        val bornes = rep.bodyAsChannel().readBuffer(
                            limite.toLong() + 1
                        ).readByteArray()
                        if (bornes.size > limite || (code != 200 && !profondeurProbleme(bornes))) {
                            return@execute ResultatAppel.HorsContrat(code)
                        }
                        bornes
                    }
                    val lue = Reponse<P, D>(
                        code,
                        media,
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
            } catch (e: Exception) {
                if (statut == null && page != null &&
                    generateSequence<Throwable>(e) { it.cause }.any { it is EnvoiNonCommence }
                ) {
                    page.nonEnvoye()
                }
                indisponible(statut, sansMotif)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ResultatAppel.RequeteInvalide
        }
        return verrou.withLock {
            val memeLangue = langueAuDepart == langue.value
            if (!lieSession) {
                return@withLock if (memeLangue) resultat else ResultatAppel.Injoignable
            }
            if (generation != attendu) return@withLock ResultatAppel.SessionFermee
            if (!memeLangue && !action.ouverture && !action.defi && reponse?.terminee != true) {
                return@withLock ResultatAppel.Injoignable
            }
            if (statut == 403 && envoi != null && !action.actualisation && page == null) {
                suivi?.demander()
            }
            if (page != null && !pageAutorisee(page.chemin, page.identite)) {
                return@withLock ResultatAppel.DroitManquant
            }
            if (resultat is ResultatAppel.Succes) {
                val lue = reponse
                val ouverture = lue?.ouverture
                when {
                    ouverture != null && action.actualisation -> {
                        remplacer(
                            Connexion(
                                ouverture.jeton,
                                ouverture.vue,
                                if (action.conditionnelle) {
                                    ouverture.etapes
                                } else {
                                    connexion?.etapes.orEmpty()
                                },
                                etag,
                                langueAuDepart.balise
                            ),
                            memeSession = ouverture.jeton == connexion?.jeton,
                            projectionFraiche = true
                        )
                    }

                    ouverture != null -> {
                        langueARelire.value = !memeLangue
                        remplacer(ouverture.dansLangue(langueAuDepart.balise.takeIf { memeLangue }))
                    }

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
            if (memeLangue) resultat else ResultatAppel.Injoignable
        }
    }

    private fun <M> indisponible(code: Int?, sansMotif: M) = if (code != null && code in 400..599) {
        ResultatAppel.Refus(code, sansMotif)
    } else {
        ResultatAppel.Injoignable
    }
}

// Le décodeur de problèmes existant reçoit un document borné, y compris en profondeur.
private fun profondeurProbleme(octets: ByteArray): Boolean {
    var profondeur = 0
    var chaine = false
    var echappe = false
    for (octet in octets) {
        val c = octet.toInt().toChar()
        if (chaine) {
            if (echappe) {
                echappe = false
            } else if (c ==
                '\\'
            ) {
                echappe = true
            } else if (c == '"') {
                chaine = false
            }
        } else {
            when (c) {
                '"' -> chaine = true
                '{', '[' -> if (++profondeur > 16) return false
                '}', ']' -> if (--profondeur < 0) return false
            }
        }
    }
    return profondeur == 0 && !chaine
}
