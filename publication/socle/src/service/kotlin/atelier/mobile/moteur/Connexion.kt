package atelier.mobile.moteur

import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

internal class ActionSession(
    val etape: String? = null,
    val reconnecter: Boolean = false,
    val defi: Boolean = false,
    val expiration: Int? = null,
    val renvoi: Boolean = false,
    val attente: String? = null,
    val ouverture: Boolean = false,
    val actualisation: Boolean = false,
    val conditionnelle: Boolean = false
)

internal class Defi(
    val reference: String,
    val vue: EtapeConnexion.CodeRecu,
    private val expiration: TimeSource.Monotonic.ValueTimeMark? =
        vue.dureeSecondes?.let { TimeSource.Monotonic.markNow() + it.seconds },
    private val reprise: TimeSource.Monotonic.ValueTimeMark? =
        vue.delaiSecondes?.let { TimeSource.Monotonic.markNow() + it.seconds }
) {
    fun valide() = expiration?.hasPassedNow() != true

    fun peutRenvoyer() = reprise?.hasNotPassedNow() != true

    fun avecDelai(delai: Long) = Defi(
        reference,
        EtapeConnexion.CodeRecu(vue.dureeSecondes, delai),
        expiration,
        TimeSource.Monotonic.markNow() + delai.seconds
    )
}

internal fun JsonElement?.pointeur(chemin: String): JsonElement? {
    if (chemin.isEmpty()) return this
    return chemin.drop(1).split('/').fold(this) { valeur, segment ->
        val cle = segment.replace("~1", "/").replace("~0", "~")
        when (valeur) {
            is JsonObject -> valeur[cle]
            is JsonArray -> cle.toIntOrNull()?.let(valeur::getOrNull)
            else -> null
        }
    }
}

internal fun JsonElement?.duree(): Long =
    requireNotNull((this as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull)
        .also { require(it in 0..Int.MAX_VALUE.toLong()) }

internal fun menus(
    brut: JsonElement?,
    chemins: Set<String>,
    titre: String,
    chemin: String,
    actions: String?,
    enfants: String?,
    profondeur: Int = 0
): List<Menu> {
    if (brut == null || brut == JsonNull) return emptyList()
    require(brut is JsonArray && profondeur <= 64)
    return brut.mapNotNull { item ->
        val libelle = texte(requireNotNull(item.pointeur(titre)))
        val cheminDemande = item.pointeur(chemin).chaine()
        val route = cheminDemande?.takeIf { it in chemins && cheminMenu(it) }
        val droits = actions?.let {
            item.pointeur(it)
        }?.takeUnless { it == JsonNull }?.let(::textes).orEmpty()
        val suivants = enfants?.let {
            menus(
                item.pointeur(it),
                chemins,
                titre,
                chemin,
                actions,
                enfants,
                profondeur + 1
            )
        }.orEmpty()
        if (route == null &&
            suivants.isEmpty()
        ) {
            null
        } else {
            Menu(libelle, route.orEmpty(), droits, suivants).also {
                it.ancetreAdmis = cheminDemande.isNullOrEmpty() || route != null
            }
        }
    }
}

internal fun textes(brut: JsonElement) = (brut as JsonArray).map(::texte)

internal fun codesMenu(menu: List<Menu>): List<String> = menu.flatMap { item ->
    item.actions.filter {
        item.chemin.isNotEmpty() && actionMenu(it)
    }.map { item.chemin + "#" + it } +
        codesMenu(item.enfants)
}

internal fun <P, D> projeterSession(
    valeur: JsonElement,
    serie: KSerializer<P>,
    sujet: String,
    jeton: String,
    chemins: String,
    menu: String,
    permissions: String?,
    titre: String,
    chemin: String,
    actions: String?,
    enfants: String?,
    droits: Iterable<D>,
    code: (D) -> String,
    etapes: List<Triple<String, String, JsonElement>>,
    jetonEnvoye: String?,
    fixerJeton: Boolean
): Connexion<P, D> {
    val routes = textes(requireNotNull(valeur.pointeur(chemins))).toSet()
    val menuRecu = valeur.pointeur(menu)
    require(!fixerJeton || menuRecu is JsonArray) { "Menu attendu : $menu" }
    val arbre = menus(menuRecu, routes, titre, chemin, actions, enfants)
    val permissionsRecues = permissions?.let {
        textes(requireNotNull(valeur.pointeur(it)))
    }.orEmpty()
    val codes = if (actions == null) {
        permissionsRecues
    } else {
        permissionsRecues.filterNot { it.startsWith('/') && '#' in it } + codesMenu(arbre)
    }
    val personne = jsonMoteur.decodeFromJsonElement(serie, requireNotNull(valeur.pointeur(sujet)))
    val obligations = etapes.takeIf {
        jetonEnvoye == null || fixerJeton
    }.orEmpty().mapNotNull { (id, pointeur, attendu) ->
        val champ = requireNotNull(valeur.pointeur(pointeur)) { "Étape absente : $pointeur" }
        if (attendu == JsonPrimitive(true)) {
            require(champ == attendu || champ == JsonPrimitive(false)) {
                "Étape booléenne attendue : $pointeur"
            }
        }
        id.takeIf { champ == attendu }
    }
    return Connexion(
        jetonEnvoye.takeIf { fixerJeton }
            ?: valeur.pointeur(jeton)?.takeUnless { it == JsonNull }?.let(::texte)
            ?: requireNotNull(jetonEnvoye),
        SessionActive(personne, arbre, droits.filter { code(it) in codes }.toSet()),
        obligations
    )
}
