package atelier.mobile.moteur

import io.ktor.http.ContentType
import io.ktor.http.content.TextContent
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map

internal class OperationPage(
    val id: String,
    val verbe: String,
    val suffixe: String,
    val dansChemin: Boolean,
    val mediaEnvoi: String?,
    val medias: Set<String>
)

class ReponsePage internal constructor(val media: String, val octets: ByteArray)

/** Raccord réservé au lecteur. La frontière interdit son usage dans l’interface. */
class PagesAtelier internal constructor(
    private val fil: Fil<*, *>,
    private val adresse: String,
    private val lecture: OperationPage,
    private val ecriture: OperationPage,
    val relireSession: suspend () -> Unit
) {
    val session: StateFlow<Long?> = fil.identite
    val signal: StateFlow<Long> = fil.relirePages
    val actualisationLangue: StateFlow<Boolean> = fil.actualisationLangue
    val changementsLangue = fil.langueAffichee.map { it.revision }
    val revisionLangue get() = fil.langueAffichee.value.revision

    fun permet(chemin: String, session: Long): Boolean = fil.pageAutorisee(chemin, session)

    suspend fun lire(chemin: String, session: Long) = appeler(lecture, chemin, session)

    suspend fun agir(
        chemin: String,
        session: Long,
        message: String,
        nonEnvoye: () -> Unit = {}
    ): ResultatAppel<ReponsePage, Unit> {
        if (message.length > LIMITE_REFUS_PAGE ||
            message.encodeToByteArray().size > LIMITE_REFUS_PAGE
        ) {
            return ResultatAppel.RequeteInvalide
        }
        return appeler(ecriture, chemin, session, message, nonEnvoye)
    }

    suspend fun image(
        chemin: String,
        session: Long,
        ressource: String
    ): ResultatAppel<ByteArray, Unit> {
        val prefixe = "/pages/images/"
        val nom = ressource.removePrefix(prefixe)
        if (ressource != prefixe + nom || !nomImage.matches(nom)) {
            return ResultatAppel.RequeteInvalide
        }
        return fil.appel(
            "image-page", "GET", { prefixe + nom }, emptySet(), false, Unit, { _, _ -> },
            adresse, page = RequetePage(chemin, session, setOf("image/png"), 256 * 1024),
            decoder = { it.page("image/png") }
        )
    }

    private suspend fun appeler(
        operation: OperationPage,
        chemin: String,
        session: Long,
        message: String? = null,
        nonEnvoye: () -> Unit = {}
    ): ResultatAppel<ReponsePage, Unit> = fil.appel(
        operation.id,
        operation.verbe,
        {
            val page = if (operation.dansChemin) {
                "/${segment(chemin.removePrefix("/").ifEmpty { "/" })}"
            } else {
                ""
            }
            "/pages$page${operation.suffixe}"
        },
        emptySet(),
        false,
        Unit,
        { _, _ -> },
        adresse,
        page = RequetePage(chemin, session, operation.medias, nonEnvoye = nonEnvoye),
        preparer = {
            Pair(
                { if (!operation.dansChemin) parametre("chemin", chemin) },
                message?.let {
                    TextContent(it, ContentType.parse(requireNotNull(operation.mediaEnvoi)))
                }
            )
        },
        decoder = {
            val media = it.formatPage()
            ReponsePage(media, it.page(media))
        }
    )
}

private val nomImage = Regex("[A-Za-z0-9_-]{1,64}\\.png")

interface SourcePages {
    val session: StateFlow<SessionActive<*, *>?>
    val etape: StateFlow<EtapeConnexion?>
    val pagesAtelier: PagesAtelier
}
