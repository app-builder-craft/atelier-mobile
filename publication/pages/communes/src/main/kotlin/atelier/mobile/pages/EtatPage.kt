package atelier.mobile.pages

/** L’application choisit comment présenter chaque état sous son propre thème. */
sealed interface EtatPage {
    data class Chargement(val pageVisible: Boolean) : EtatPage
    data object Affichee : EtatPage
    data class HorsLigne(val pageVisible: Boolean) : EtatPage
    data object Envoi : EtatPage
    data class NonEnvoye(val tentative: Int) : EtatPage
    data object SansReponse : EtatPage
    data class Refus(val message: String?, val auChamp: Boolean = false) : EtatPage
    data class Indisponible(val message: String?) : EtatPage
}
