package atelier.mobile.pages.communes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import atelier.mobile.moteur.Service
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

internal class BrouillonPage {
    val verrou = Mutex()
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

    fun effacer() {
        valeurs.clear()
        erreurs = emptyMap()
    }
}

/** Seule la saisie reste en mémoire pendant une recréation de l’activité. */
internal class BrouillonsPages : ViewModel() {
    private var source: Service? = null
    private var surveillance: Job? = null
    private val brouillons = linkedMapOf<Pair<Long, String>, BrouillonPage>()

    fun obtenir(service: Service, identite: Long, chemin: String): BrouillonPage {
        if (source !== service) {
            surveillance?.cancel()
            brouillons.values.forEach(BrouillonPage::effacer)
            brouillons.clear()
            source = service
            surveillance = viewModelScope.launch {
                val pages = service.pagesAtelier
                combine(pages.session, service.session, service.etape) { session, _, _ -> session }
                    .collect { session ->
                        brouillons.entries.removeAll { (cle, brouillon) ->
                            val (id, route) = cle
                            val retirer = id != session || !pages.permet(route, id)
                            if (retirer) brouillon.effacer()
                            retirer
                        }
                    }
            }
        }
        val cle = identite to chemin
        val cours = brouillons.remove(cle) ?: BrouillonPage()
        brouillons[cle] = cours
        if (brouillons.size > 8) brouillons.remove(brouillons.keys.first())?.effacer()
        return cours
    }
}
