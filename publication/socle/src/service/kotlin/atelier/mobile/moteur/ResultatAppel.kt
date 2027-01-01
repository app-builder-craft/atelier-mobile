package atelier.mobile.moteur

import java.io.InputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonPrimitive

sealed interface ResultatAppel<out T, out M> {
    class Succes<T>(val valeur: T) : ResultatAppel<T, Nothing>
    class Refus<M>(
        val statut: Int,
        val motif: M,
        val champs: List<ErreurChamp> = emptyList(),
        val message: String? = null
    ) : ResultatAppel<Nothing, M>
    data object DroitManquant : ResultatAppel<Nothing, Nothing>
    data object SessionFermee : ResultatAppel<Nothing, Nothing>
    data object RequeteInvalide : ResultatAppel<Nothing, Nothing>
    data object Injoignable : ResultatAppel<Nothing, Nothing>
    data class HorsContrat(val statut: Int?) : ResultatAppel<Nothing, Nothing>
}

class ErreurChamp internal constructor(val champ: String, val message: String)

@Serializable(with = SerieChamp::class)
sealed interface Champ<out T> {
    data object Absent : Champ<Nothing>
    class Present<T>(val valeur: T?) : Champ<T>
}

sealed class PieceJointe(val nom: String?, val type: String) {
    internal class Flux(nom: String, type: String, val ouvrir: () -> InputStream) :
        PieceJointe(nom, type)

    companion object {
        @JvmSynthetic
        fun depuisFlux(nom: String, type: String, ouvrir: () -> InputStream): PieceJointe =
            Flux(nom, type, ouvrir)
    }
}

class Fichier(nom: String?, val octets: ByteArray, type: String = "application/octet-stream") :
    PieceJointe(nom, type)

sealed interface EtapeConnexion {
    class CodeRecu internal constructor(val dureeSecondes: Long?, val delaiSecondes: Long? = null) :
        EtapeConnexion
    data class Obligation(val id: String) : EtapeConnexion
}

class Menu internal constructor(
    val titre: String,
    val chemin: String,
    actions: List<String>,
    enfants: List<Menu> = emptyList()
) {
    @set:JvmSynthetic
    internal var ancetreAdmis = true
    private val enfantsRecus = enfants.toList()
    val enfants: List<Menu> get() = enfantsRecus.toList()
    private val actionsRecues = actions.toList()
    val actions: List<String> get() = actionsRecues.toList()
}

class SessionActive<out P, out D> internal constructor(
    val personne: P,
    menu: List<Menu>,
    droits: Set<D>
) {
    private val menuRecu = menu.toList()
    private val droitsRecus = droits.toSet()
    val menu: List<Menu> get() = menuRecu.toList()
    val droits: Set<D> get() = droitsRecus.toSet()
    private val chemins = buildSet {
        fun ajouter(entrees: List<Menu>) {
            entrees.forEach {
                if (it.chemin.isNotEmpty()) add(it.chemin)
                ajouter(it.enfants)
            }
        }
        ajouter(menuRecu)
    }

    internal fun permetPageDecrite(chemin: String): Boolean {
        fun contient(entrees: List<Menu>): Boolean = entrees.any {
            it.ancetreAdmis && (it.chemin == chemin || contient(it.enfants))
        }
        return contient(menuRecu)
    }

    /** Les chemins connus sont ceux pour lesquels l’application a un écran. */
    fun cheminsInconnus(cheminsConnus: Set<String>): Set<String> = chemins - cheminsConnus

    internal fun permetPage(chemin: String, requis: Set<@UnsafeVariance D>): Boolean =
        chemin in chemins && autorise(requis)

    internal fun autorise(requis: Set<@UnsafeVariance D>) = droitsRecus.containsAll(requis)
}

internal class Connexion<P, D>(
    val jeton: String,
    val vue: SessionActive<P, D>,
    val etapes: List<String> = emptyList(),
    val etag: String? = null,
    val langue: String? = "fr"
) {
    fun sansPremiereEtape() = Connexion(jeton, vue, etapes.drop(1), etag, langue)

    fun dansLangue(balise: String?) = Connexion(jeton, vue, etapes, etag, balise)

    init {
        require(jeton.isNotEmpty() && jeton.none { it.isWhitespace() || it.isISOControl() })
    }
}

internal fun cheminMenu(chemin: String) =
    chemin == "/" || chemin.matches(Regex("/(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_-]+"))

internal fun actionMenu(action: String) = action.isNotEmpty() &&
    action.none { it.isWhitespace() || it <= ' ' || it == '#' || it == '\u007f' }

internal fun texte(brut: JsonElement) = brut.jsonPrimitive.let {
    require(it.isString)
    it.content
}

@Serializable(with = SerieValeurJson::class)
class ValeurJson internal constructor(internal val brut: JsonElement) {
    fun serialiser(): String = brut.toString()

    companion object {
        fun lire(source: String) = ValeurJson(Json.parseToJsonElement(source))
    }
}
