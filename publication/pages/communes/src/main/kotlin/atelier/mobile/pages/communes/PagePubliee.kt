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
import atelier.mobile.moteur.SourcePages
import atelier.mobile.pages.EtatPage
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Affiche un chemin du menu sous le thème courant. */
@Composable
fun SourcePages.PagePubliee(
    lecteurs: Map<String, LecteurPage>,
    chemin: String,
    modifier: Modifier = Modifier,
    etat: @Composable (EtatPage) -> Unit,
    ouvrir: (String) -> Unit
) {
    val menu by session.collectAsState()
    val obligation by etape.collectAsState()
    val identite by pagesAtelier.session.collectAsState()
    val courant = identite
    if (courant == null || menu == null || obligation != null) {
        etat(EtatPage.Indisponible(null))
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
        val actions = menu?.menu.orEmpty().actionsDe(chemin)
        LaunchedEffect(memoire, vie, actions) {
            vie.repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    pagesAtelier.signal.collect { memoire.relire() }
                } finally {
                    memoire.suspendre()
                }
            }
        }
        val envois = rememberCoroutineScope()
        val visible = pagesAtelier.permet(chemin, courant)
        etat(
            if (visible) {
                memoire.etat
            } else {
                memoire.etat as? EtatPage.Indisponible ?: EtatPage.Indisponible(null)
            }
        )
        memoire.brouillon.page?.takeIf { visible }?.let { document ->
            key(document) {
                val auPremierPlan = { vie.currentState.isAtLeast(Lifecycle.State.STARTED) }
                val ouvrirCourant by rememberUpdatedState(ouvrir)
                val hote = remember {
                    object : HotePage {
                        override val saisie = memoire.brouillon.valeurs.toMap()
                        override val erreurs get() = memoire.brouillon.erreurs
                        override fun saisir(champ: String, valeur: Any, initial: Any?) {
                            memoire.saisir(document, champ, valeur, initial)
                        }
                        override suspend fun image(url: String) = memoire.image(document, url)
                        override fun ouvrir(url: String) {
                            if (auPremierPlan()) memoire.naviguer(document, url, ouvrirCourant)
                        }
                        override suspend fun agir(geste: GestePage) {
                            if (auPremierPlan()) {
                                envois.launch(start = CoroutineStart.UNDISPATCHED) {
                                    memoire.agir(document, geste)
                                }
                            }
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
    var etat by mutableStateOf<EtatPage>(EtatPage.Chargement(brouillon.page != null))
        private set
    private var pret = false

    private fun autorisee(document: PageLue) =
        brouillon.page === document && service.permet(chemin, identite)

    fun saisir(document: PageLue, champ: String, valeur: Any, initial: Any?) {
        if (!autorisee(document)) return
        brouillon.saisir(champ, valeur, initial)
        if ((brouillon.dernierEnvoi as? EtatPage.Refus)?.auChamp == true &&
            brouillon.erreurs.isEmpty()
        ) {
            brouillon.dernierEnvoi = null
            if (pret) etat = EtatPage.Affichee
        }
    }

    suspend fun image(document: PageLue, url: String): ByteArray? {
        if (!autorisee(document)) return null
        brouillon.images[url]?.let { return it }
        if (!pret) return null
        val reponse = service.image(chemin, identite, url)
        return (reponse as? ResultatAppel.Succes)?.valeur?.takeIf { autorisee(document) }?.also {
            if (brouillon.images.size < 4) brouillon.images[url] = it
        }
    }

    fun naviguer(document: PageLue, destination: String, ouvrir: (String) -> Unit) {
        if (autorisee(document) && pret && !verrou.isLocked &&
            service.permet(destination, identite)
        ) {
            ouvrir(destination)
        }
    }

    fun suspendre() {
        pret = false
    }

    suspend fun relire() = verrou.withLock { lire() }

    private suspend fun lire(apresEnvoi: Boolean = false) {
        pret = false
        val revision = brouillon.revision
        if (!apresEnvoi) etat = EtatPage.Chargement(brouillon.page != null)
        val resultat = service.lire(chemin, identite)
        if (revision != brouillon.revision) return
        val raisonEnvoi = (brouillon.dernierEnvoi as? EtatPage.Refus)?.message.takeIf { apresEnvoi }
        when (resultat) {
            is ResultatAppel.Succes -> if (!publier(resultat.valeur, revision)) masquer()

            ResultatAppel.Injoignable -> {
                etat = brouillon.dernierEnvoi?.takeIf { apresEnvoi || it == EtatPage.SansReponse }
                    ?: EtatPage.HorsLigne(brouillon.page != null)
            }

            is ResultatAppel.Refus -> refuserLecture(
                resultat.statut,
                resultat.message ?: raisonEnvoi
            )

            is ResultatAppel.HorsContrat -> refuserLecture(resultat.statut, raisonEnvoi)

            ResultatAppel.SessionFermee, ResultatAppel.DroitManquant -> retirer(raisonEnvoi)

            ResultatAppel.RequeteInvalide -> masquer()
        }
    }

    suspend fun agir(document: PageLue, geste: GestePage) {
        if (!pret || !autorisee(document) || !verrou.tryLock()) return
        try {
            val champs = document.saisies
            val envoyees = geste.liaisons.values.filter { it in champs }.associateWith(geste.valeur)
            val revision = brouillon.revision
            pret = false
            etat = EtatPage.Envoi
            // Une fermeture de l’écran pendant l’envoi laisse aussi une issue inconnue.
            brouillon.dernierEnvoi = EtatPage.SansReponse
            when (val resultat = service.agir(chemin, identite, geste.corps)) {
                is ResultatAppel.Succes -> {
                    if (autorisee(document)) {
                        envoyees.forEach { (champ, envoye) ->
                            val valeur = geste.valeur(champ)
                            if (valeur == envoye) {
                                brouillon.valeurs.remove(champ)
                            } else if (valeur != null) {
                                brouillon.valeurs[champ] = valeur
                            }
                        }
                        brouillon.erreurs = emptyMap()
                    }
                    if (!publier(resultat.valeur, revision, apresSucces = true)) {
                        relireApresCoupure()
                    }
                }

                is ResultatAppel.Refus -> {
                    if (resultat.statut == 422 && autorisee(document)) {
                        brouillon.erreurs = resultat.champs.mapNotNull { refus ->
                            val pointeur = refus.champ.removePrefix("#")
                            val champ = if (pointeur.startsWith("/action/context/")) {
                                geste.liaisons[pointeur.removePrefix("/action/context/")]
                            } else {
                                pointeur
                            }
                            champ?.takeIf { it in champs }?.let { it to refus.message }
                        }.toMap()
                    }
                    val auChamp = resultat.statut == 422 && brouillon.erreurs.isNotEmpty()
                    refuserGeste(resultat.statut, resultat.message.takeUnless { auChamp }, auChamp)
                }

                ResultatAppel.Injoignable -> relireApresCoupure()

                ResultatAppel.RequeteInvalide -> refuserGeste(null, null)

                is ResultatAppel.HorsContrat -> if (resultat.statut in 400..599) {
                    refuserGeste(resultat.statut, null)
                } else {
                    relireApresCoupure()
                }

                ResultatAppel.SessionFermee, ResultatAppel.DroitManquant -> retirer(null)
            }
        } finally {
            verrou.unlock()
        }
    }

    private suspend fun relireApresCoupure() {
        signaler(EtatPage.SansReponse)
        lire(apresEnvoi = true)
    }

    private suspend fun refuserGeste(statut: Int?, message: String?, auChamp: Boolean = false) {
        if (statut == 401) {
            retirer(message)
            return
        }
        val refus = EtatPage.Refus(message, auChamp)
        signaler(refus)
        if (statut == 403) {
            service.relireSession()
            signaler(refus)
        }
        if (statut == 403 || statut == 404 || statut == 409 || (statut ?: 0) >= 500) {
            lire(apresEnvoi = true)
        } else {
            pret = brouillon.page != null && service.permet(chemin, identite)
        }
    }

    private fun signaler(issue: EtatPage) {
        brouillon.dernierEnvoi = issue
        etat = issue
    }

    private suspend fun publier(
        reponse: ReponsePage,
        revision: Long,
        apresSucces: Boolean = false
    ): Boolean {
        val suivante =
            withContext(Dispatchers.Default) { lecteurs[reponse.media]?.lire(reponse.octets) }
        if (revision != brouillon.revision || !service.permet(chemin, identite)) return false
        if (suivante == null) return false
        val champs = suivante.saisies
        brouillon.valeurs.keys.retainAll(champs)
        brouillon.erreurs = brouillon.erreurs.filterKeys { it in champs }
        val refusSansChamp = (brouillon.dernierEnvoi as? EtatPage.Refus)?.auChamp == true &&
            brouillon.erreurs.isEmpty()
        if (apresSucces || refusSansChamp) brouillon.dernierEnvoi = null
        brouillon.images.clear()
        brouillon.page = suivante
        pret = true
        etat = brouillon.dernierEnvoi ?: EtatPage.Affichee
        return true
    }

    fun refuser(document: PageLue) {
        if (brouillon.page === document) masquer()
    }

    private fun masquer(message: String? = null) {
        pret = false
        brouillon.invaliderPage()
        etat = EtatPage.Indisponible(message)
    }

    private fun retirer(message: String?) {
        brouillon.effacer()
        pret = false
        etat = EtatPage.Indisponible(message)
    }

    private suspend fun refuserLecture(statut: Int?, message: String?) {
        when (statut) {
            401, 403, 404 -> {
                retirer(message)
                if (statut != 401) service.relireSession()
            }

            406, 200 -> masquer(message)

            else -> etat = brouillon.dernierEnvoi ?: EtatPage.Refus(message)
        }
    }
}
