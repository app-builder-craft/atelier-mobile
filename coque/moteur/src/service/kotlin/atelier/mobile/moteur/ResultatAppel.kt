package atelier.mobile.moteur

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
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

sealed interface Champ<out T> {
    data object Absent : Champ<Nothing>
    class Present<T>(val valeur: T?) : Champ<T>
}

class Fichier(
    val nom: String?,
    val octets: ByteArray,
    val type: String = "application/octet-stream"
)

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
    val enfants: List<Menu> = enfants.toList()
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

    internal fun autorise(requis: Set<@UnsafeVariance D>) = droitsRecus.containsAll(requis)
}

internal class Connexion<P, D>(
    val jeton: String,
    val vue: SessionActive<P, D>,
    val etapes: List<String> = emptyList()
) {
    fun sansPremiereEtape() = Connexion(jeton, vue, etapes.drop(1))

    init {
        require(jeton.matches(Regex("[A-Za-z0-9._~+/-]+=*")))
    }
}

internal fun cheminMenu(chemin: String) =
    chemin == "/" || chemin.matches(Regex("/(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_-]+"))

internal fun actionMenu(action: String) = action.isNotEmpty() &&
    action.none { it.isWhitespace() || it <= ' ' || it == '#' || it == '\u007f' }

internal inline fun <T> nullable(valeur: JsonElement, lire: (JsonElement) -> T): T? =
    if (valeur == JsonNull) null else lire(valeur)

internal fun texte(brut: JsonElement) = brut.jsonPrimitive.let {
    require(it.isString)
    it.content
}

internal fun entier(brut: JsonElement) = brut.jsonPrimitive.let {
    require(!it.isString)
    requireNotNull(it.intOrNull)
}

internal fun nombre(brut: JsonElement) = brut.jsonPrimitive.let {
    require(!it.isString)
    requireNotNull(it.doubleOrNull).also { n -> require(n.isFinite()) }
}

internal fun booleen(brut: JsonElement) = brut.jsonPrimitive.let {
    require(!it.isString)
    requireNotNull(it.booleanOrNull)
}

internal fun verifierUuid(texte: String) {
    require(texte.matches(Regex("[a-fA-F0-9]{8}(-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}")))
}

internal fun nul(brut: JsonElement): Nothing? {
    require(brut == JsonNull)
    return null
}

internal fun verifierCourriel(texte: String) {
    require(texte.matches(Regex("[^\\s@]+@[^\\s@]+")))
}

class ValeurJson internal constructor(internal val brut: JsonElement) {
    fun serialiser(): String = brut.toString()

    companion object {
        fun lire(source: String) = ValeurJson(Json.parseToJsonElement(source))
    }
}
