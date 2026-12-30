package atelier.mobile.moteur

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.ParametersBuilder
import io.ktor.http.content.OutgoingContent
import io.ktor.http.contentType
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.readByteArray

internal class Fil<P, D>(moteur: HttpClientEngine, private val conservation: Conservation<P, D>?) {
    private val http = HttpClient(moteur) {
        followRedirects = false
        expectSuccess = false
    }
    private val verrou = Mutex()
    private var connexion = conservation?.lire()
    private val vue = MutableStateFlow(connexion?.vue)
    private val progression = MutableStateFlow<EtapeConnexion?>(null)
    val session = vue.asStateFlow()
    val etape = progression.asStateFlow()
    private var defi: Defi? = null
    private var generation = 0L

    fun peut(droit: D) = progression.value == null && vue.value?.autorise(setOf(droit)) == true

    fun fermer() = http.close()

    suspend fun oublier() = verrou.withLock { remplacer(null) }

    private suspend fun remplacer(nouvelle: Connexion<P, D>?, attente: Defi? = null) {
        if (conservation == null) {
            publier(nouvelle, attente)
        } else {
            withContext(Dispatchers.IO + NonCancellable) {
                conservation.enregistrer(nouvelle)
                publier(nouvelle, attente)
            }
        }
    }

    private fun publier(nouvelle: Connexion<P, D>?, attente: Defi?) {
        connexion = nouvelle
        defi = attente
        generation++
        progression.value =
            attente?.vue ?: nouvelle?.etapes?.firstOrNull()?.let(EtapeConnexion::Obligation)
        vue.value = nouvelle?.vue
    }

    suspend fun <T, M> appel(
        verbe: String,
        chemin: () -> String,
        requis: Set<D>?,
        fermer: Boolean,
        sansMotif: M,
        motiver: (Int, String) -> M,
        adresse: String,
        action: ActionSession = ActionSession(),
        statutAttendu: Int?,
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
                if (!fermer && !action.actualiser &&
                    (!avant.vue.droitsVerifies || etapeCourante != action.etape)
                ) {
                    return ResultatAppel.SessionFermee
                }
                if (!avant.vue.autorise(requis)) return ResultatAppel.DroitManquant
            }
            avant to generation
        }
        val envoi = if (requis == null) null else sessionAuDepart
        var attendu = depart
        var statut: Int? = null
        var reponse: Reponse<P, D>? = null
        val secrets = listOfNotNull(sessionAuDepart?.jeton, reference)
        val resultat = try {
            val destination = adresse + chemin()
            val (query, corps) = preparer(reference)
            try {
                withTimeoutOrNull(15_000) {
                    http.prepareRequest(destination) {
                        method = HttpMethod.parse(verbe)
                        envoi?.let { bearerAuth(it.jeton) }
                        url.encodedParameters.query()
                        if (corps != null) setBody(corps)
                    }.execute { rep ->
                        val code = rep.status.value
                        statut = code
                        val encoreCourante = verrou.withLock {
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
                        val limite = 16L * 1024 * 1024 + 1
                        val paquet = rep.bodyAsChannel().readBuffer(limite)
                        require(paquet.size < limite)
                        val octets = paquet.readByteArray()
                        val lue = Reponse<P, D>(
                            code,
                            rep.contentType()?.withoutParameters()?.toString(),
                            octets,
                            rep.headers[HttpHeaders.ContentDisposition],
                            secrets
                        )
                        reponse = lue
                        when (code) {
                            in 400..599 -> {
                                if (code == 429 &&
                                    action.attente != null
                                ) {
                                    lue.lireDelai(action.attente)
                                }
                                lue.refus(sansMotif, motiver)
                            }

                            in 200..299 -> try {
                                require(statutAttendu == null || code == statutAttendu)
                                ResultatAppel.Succes(decoder(lue))
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                ResultatAppel.HorsContrat(code)
                            }

                            else -> ResultatAppel.Injoignable
                        }
                    }
                } ?: indisponible(statut, sansMotif)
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
        return verrou.withLock {
            if (generation != attendu) return@withLock ResultatAppel.SessionFermee
            if (resultat is ResultatAppel.Succes) {
                val lue = reponse
                when {
                    lue?.ouverture != null -> remplacer(lue.ouverture)

                    lue?.defi != null -> remplacer(null, lue.defi)

                    lue?.terminee == true -> remplacer(
                        if (action.reconnecter) null else connexion?.sansPremiereEtape()
                    )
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
