package atelier.mobile.pages.communes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import atelier.mobile.moteur.PagesAtelier
import atelier.mobile.moteur.ReponsePage
import atelier.mobile.moteur.ResultatAppel
import atelier.mobile.moteur.Service
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Affiche un chemin du menu sous le thème courant. */
@Composable
fun Service.PagePubliee(
    lecteurs: Map<String, LecteurPage>,
    chemin: String,
    modifier: Modifier = Modifier,
    indisponible: () -> Unit = {},
    ouvrir: (String) -> Unit
) {
    val menu by session.collectAsState()
    val obligation by etape.collectAsState()
    val identite by pagesAtelier.session.collectAsState()
    val courant = identite
    val replier by rememberUpdatedState(indisponible)
    if (courant == null || menu == null || obligation != null ||
        !pagesAtelier.permet(chemin, courant)
    ) {
        LaunchedEffect(chemin, courant) { replier() }
        return
    }

    key(this, chemin, courant) {
        val vue = LocalView.current
        val memoire = remember(vue) {
            val proprietaire = requireNotNull(vue.findViewTreeViewModelStoreOwner())
            val fabrique = viewModelFactory { initializer { BrouillonsPages() } }
            val brouillons = ViewModelProvider.create(
                proprietaire,
                fabrique
            )[BrouillonsPages::class]
            PageEnMemoire(
                pagesAtelier,
                chemin,
                courant,
                brouillons.obtenir(this, courant, chemin),
                lecteurs
            )
        }
        val vie = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(memoire, vie) {
            vie.repeatOnLifecycle(Lifecycle.State.STARTED) {
                pagesAtelier.signal.collect { memoire.relire() }
            }
        }
        if (memoire.retirer) LaunchedEffect(memoire) { replier() }
        memoire.page?.let { document ->
            key(document) {
                val auPremierPlan = { vie.currentState.isAtLeast(Lifecycle.State.STARTED) }
                val ouvrirCourant by rememberUpdatedState(ouvrir)
                val hote = remember {
                    object : HotePage {
                        override val saisie = memoire.brouillon.valeurs.toMap()
                        override val erreurs get() = memoire.brouillon.erreurs
                        override fun saisir(champ: String, valeur: Any, initial: Any?) {
                            if (!memoire.autorisee(document)) return
                            memoire.brouillon.saisir(champ, valeur, initial)
                        }
                        override suspend fun image(url: String) = memoire.image(document, url)
                        override fun ouvrir(url: String) {
                            if (auPremierPlan()) memoire.naviguer(document, url, ouvrirCourant)
                        }
                        override suspend fun agir(geste: GestePage) {
                            if (auPremierPlan()) memoire.agir(document, geste)
                        }
                        override fun refuser() = memoire.refuser(document)
                    }
                }
                document.Afficher(hote, modifier)
            }
        }
    }
}

private class PageEnMemoire(
    private val service: PagesAtelier,
    private val chemin: String,
    private val identite: Long,
    val brouillon: BrouillonPage,
    private val lecteurs: Map<String, LecteurPage>
) {
    private val verrou = brouillon.verrou
    var page by mutableStateOf<PageLue?>(null)
        private set
    var retirer by mutableStateOf(false)
        private set
    private var pret = false

    fun autorisee(document: PageLue) = page === document && service.permet(chemin, identite)

    suspend fun image(document: PageLue, url: String): ByteArray? {
        if (!autorisee(document)) return null
        val reponse = service.image(chemin, identite, url)
        return (reponse as? ResultatAppel.Succes)?.valeur?.takeIf { autorisee(document) }
    }

    fun naviguer(document: PageLue, destination: String, ouvrir: (String) -> Unit) {
        if (autorisee(document) && pret && !verrou.isLocked &&
            service.permet(destination, identite)
        ) {
            ouvrir(destination)
        }
    }

    suspend fun relire() = verrou.withLock { lire() }

    private suspend fun lire() {
        when (val resultat = service.lire(chemin, identite)) {
            is ResultatAppel.Succes -> publier(resultat.valeur)
            ResultatAppel.Injoignable -> Unit
            else -> retirer(resultat)
        }
    }

    suspend fun agir(document: PageLue, geste: GestePage) {
        if (!pret || !autorisee(document) || !verrou.tryLock()) return
        try {
            val champs = document.saisies
            val envoyees = geste.liaisons.values.filter { it in champs }.associateWith(geste.valeur)
            pret = false
            when (val resultat = service.agir(chemin, identite, geste.corps)) {
                is ResultatAppel.Succes -> {
                    envoyees.forEach { (champ, envoye) ->
                        val valeur = geste.valeur(champ)
                        if (valeur == envoye) {
                            brouillon.valeurs.remove(champ)
                        } else if (valeur != null) {
                            brouillon.valeurs[champ] = valeur
                        }
                    }
                    brouillon.erreurs = emptyMap()
                    publier(resultat.valeur, relireSiInvalide = true)
                }

                is ResultatAppel.Refus -> when {
                    resultat.statut == 422 && autorisee(document) -> {
                        brouillon.erreurs = resultat.champs.mapNotNull { refus ->
                            val pointeur = refus.champ.removePrefix("#")
                            val champ = if (pointeur.startsWith("/action/context/")) {
                                geste.liaisons[pointeur.removePrefix("/action/context/")]
                            } else {
                                pointeur
                            }
                            champ?.takeIf { it in champs }?.let { it to refus.message }
                        }.toMap()
                        pret = true
                    }

                    resultat.statut >= 500 -> lire()

                    else -> retirer(resultat)
                }

                ResultatAppel.Injoignable -> lire()

                ResultatAppel.RequeteInvalide -> pret = true

                is ResultatAppel.HorsContrat -> if (resultat.statut in
                    setOf(401, 403, 404, 406)
                ) {
                    retirer(resultat)
                } else {
                    lire()
                }

                else -> retirer(resultat)
            }
        } finally {
            verrou.unlock()
        }
    }

    private suspend fun publier(reponse: ReponsePage, relireSiInvalide: Boolean = false) {
        val suivante =
            withContext(Dispatchers.Default) { lecteurs[reponse.media]?.lire(reponse.octets) }
        if (!service.permet(chemin, identite)) {
            retirer(ResultatAppel.DroitManquant)
            return
        }
        if (suivante == null) {
            if (relireSiInvalide) lire() else masquer()
            return
        }
        val champs = suivante.saisies
        brouillon.valeurs.keys.retainAll(champs)
        brouillon.erreurs = brouillon.erreurs.filterKeys { it in champs }
        page = suivante
        pret = true
        retirer = false
    }

    fun refuser(document: PageLue) {
        if (page === document) masquer()
    }

    private fun masquer() {
        pret = false
        page = null
        retirer = true
    }

    private suspend fun retirer(resultat: ResultatAppel<*, *>) {
        masquer()
        brouillon.effacer()
        val statut = when (resultat) {
            is ResultatAppel.Refus -> resultat.statut
            is ResultatAppel.HorsContrat -> resultat.statut
            else -> null
        }
        if (statut in setOf(403, 404, 406)) service.relireSession()
    }
}
