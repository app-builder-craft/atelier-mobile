package atelier.mobile.pages.communes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import atelier.mobile.moteur.Menu
import atelier.mobile.moteur.SourcePages
import atelier.mobile.pages.EtatPage
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

internal class BrouillonPage(var actions: List<String>) {
    val verrou = Mutex()
    var page by mutableStateOf<PageLue?>(null)
    var revision = 0L
        private set
    var dernierEnvoi: EtatPage? = null
    val envoiARelire get() = dernierEnvoi.takeIf {
        it is EtatPage.NonEnvoye || it == EtatPage.SansReponse
    }
    val images = mutableMapOf<String, ByteArray>()
    val valeurs = mutableMapOf<String, Any>()
    var erreurs by mutableStateOf<Map<String, String>>(emptyMap())

    fun saisir(champ: String, valeur: Any, initial: Any?) {
        erreurs = erreurs - champ
        if (valeur == initial) {
            valeurs.remove(champ)
        } else {
            valeurs[champ] = valeur
        }
    }

    fun invaliderPage() {
        revision++
        page = null
        images.clear()
        erreurs = emptyMap()
    }

    fun effacer() {
        invaliderPage()
        dernierEnvoi = null
        valeurs.clear()
    }
}

/** Documents et saisies de la session, y compris après une recréation de l’activité. */
internal class BrouillonsPages : ViewModel() {
    private var source: SourcePages? = null
    private var surveillance: Job? = null
    private val brouillons = linkedMapOf<Pair<Long, String>, BrouillonPage>()

    fun obtenir(service: SourcePages, identite: Long, chemin: String): BrouillonPage {
        if (source !== service) {
            surveillance?.cancel()
            brouillons.values.forEach(BrouillonPage::effacer)
            brouillons.clear()
            source = service
            surveillance = viewModelScope.launch {
                val pages = service.pagesAtelier
                combine(pages.session, service.session, service.etape) { id, session, _ ->
                    id to session?.menu.orEmpty()
                }.collect { (session, menu) ->
                    brouillons.entries.removeAll { (cle, brouillon) ->
                        val (id, route) = cle
                        val retirer = id != session || !pages.permet(route, id)
                        val actions = menu.actionsDe(route)
                        if (retirer) {
                            brouillon.effacer()
                        } else if (!actions.containsAll(brouillon.actions)) {
                            brouillon.invaliderPage()
                        }
                        brouillon.actions = actions
                        retirer
                    }
                }
            }
        }
        return brouillons.getOrPut(identite to chemin) {
            BrouillonPage(service.session.value?.menu.orEmpty().actionsDe(chemin))
        }
    }
}

internal fun List<Menu>.actionsDe(chemin: String): List<String> =
    premiereEntree(chemin)?.actions.orEmpty()

private fun List<Menu>.premiereEntree(chemin: String): Menu? = firstNotNullOfOrNull {
    if (it.chemin == chemin) it else it.enfants.premiereEntree(chemin)
}
