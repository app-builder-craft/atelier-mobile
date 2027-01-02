package atelier.mobile.pages.communes

import android.net.ConnectivityManager
import android.net.Network
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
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
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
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
    val enRelecture by pagesAtelier.actualisationLangue.collectAsState()
    val langue by pagesAtelier.changementsLangue.collectAsState(pagesAtelier.revisionLangue)
    val courant = identite
    if (courant == null || (menu == null && !enRelecture) || obligation != null) {
        etat(EtatPage.Indisponible(null))
        return
    }

    key(this, chemin, courant) {
        val vue = LocalView.current
        val memoire = remember(vue, langue) {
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
                langue,
                brouillons.obtenir(this, courant, chemin),
                lecteurs
            )
        }
        val vie = LocalLifecycleOwner.current.lifecycle
        val actions = menu?.menu.orEmpty().actionsDe(chemin)
        val reseau = requireNotNull(
            LocalContext.current.getSystemService(ConnectivityManager::class.java)
        )
        val visible = pagesAtelier.permet(chemin, courant) && menu != null &&
            langue == pagesAtelier.revisionLangue
        LaunchedEffect(memoire, vie, actions, reseau, visible, enRelecture) {
            if (enRelecture) return@LaunchedEffect
            vie.repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    merge(pagesAtelier.signal.map { Unit }, reseau.reseauDisponible())
                        .collect { memoire.relire() }
                } finally {
                    memoire.suspendre()
                }
            }
        }
        val envois = rememberCoroutineScope()
        val courantEtat = when {
            enRelecture -> memoire.brouillon.envoiARelire ?: EtatPage.Chargement(false)

            visible -> memoire.etat

            langue == pagesAtelier.revisionLangue ->
                memoire.etat as? EtatPage.Indisponible ?: EtatPage.Indisponible(null)

            else -> EtatPage.Indisponible(null)
        }
        key(memoire.occurrence) {
            if (courantEtat is EtatPage.Refus && courantEtat.auChamp) {
                val raison = memoire.brouillon.erreurs.values.joinToString("\n")
                Box(
                    Modifier.size(1.dp).semantics {
                        paneTitle = if (memoire.occurrence % 2 == 0) raison else "$raison\u200B"
                    }
                )
            } else {
                etat(courantEtat)
            }
        }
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

private fun ConnectivityManager.reseauDisponible() = callbackFlow {
    val suivi = object : ConnectivityManager.NetworkCallback() {
        private var courant = activeNetwork

        override fun onAvailable(network: Network) {
            if (courant != network) trySend(Unit)
            courant = network
        }

        override fun onLost(network: Network) {
            if (courant == network) courant = null
        }
    }
    registerDefaultNetworkCallback(suivi)
    awaitClose { unregisterNetworkCallback(suivi) }
}

private class PageEnMemoire(
    private val service: PagesAtelier,
    private val chemin: String,
    private val identite: Long,
    private val langue: Long,
    val brouillon: BrouillonPage,
    private val lecteurs: Map<String, LecteurPage>
) {
    private val verrou = brouillon.verrou
    var etat by mutableStateOf(
        brouillon.envoiARelire ?: EtatPage.Chargement(brouillon.page != null)
    )
        private set
    var occurrence by mutableIntStateOf(0)
        private set
    private var pret = false

    private fun autorisee(document: PageLue) =
        langue == service.revisionLangue && brouillon.page === document &&
            service.permet(chemin, identite)

    fun saisir(document: PageLue, champ: String, valeur: Any, initial: Any?) {
        if (!autorisee(document)) return
        brouillon.saisir(champ, valeur, initial)
        if ((brouillon.dernierEnvoi as? EtatPage.Refus)?.auChamp == true &&
            brouillon.erreurs.isEmpty()
        ) {
            brouillon.dernierEnvoi = null
            if (etat is EtatPage.Refus) etat = EtatPage.Affichee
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
        if (langue != service.revisionLangue) return
        pret = false
        // Lire avant le retour de la session dans cette langue ne dirait rien des droits.
        service.actualisationLangue.first { !it }
        val revision = brouillon.revision
        if (!apresEnvoi && brouillon.dernierEnvoi == null) {
            etat = EtatPage.Chargement(brouillon.page != null)
        }
        val resultat = service.lire(chemin, identite)
        if (revision != brouillon.revision || langue != service.revisionLangue) return
        if (brouillon.dernierEnvoi is EtatPage.NonEnvoye && resultat != ResultatAppel.Injoignable) {
            brouillon.dernierEnvoi = null
        }
        val raisonEnvoi = (brouillon.dernierEnvoi as? EtatPage.Refus)?.message.takeIf { apresEnvoi }
        when (resultat) {
            is ResultatAppel.Succes -> if (!publier(resultat.valeur, revision)) masquer()

            ResultatAppel.Injoignable -> {
                etat = brouillon.dernierEnvoi?.takeIf { apresEnvoi } ?: brouillon.envoiARelire
                    ?: EtatPage.HorsLigne(brouillon.page != null)
                pret = etat is EtatPage.NonEnvoye && brouillon.page != null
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
            brouillon.garderIssue = false
            brouillon.dernierEnvoi = EtatPage.SansReponse
            var nonEnvoye = false
            val resultat = service.agir(chemin, identite, geste.corps) { nonEnvoye = true }
            if (langue != service.revisionLangue) return
            when (resultat) {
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

                is ResultatAppel.Refus -> if (resultat.statut >= 500) {
                    relireApresCoupure()
                } else {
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
                    val message = resultat.message.takeUnless { auChamp }
                    refuserGeste(resultat.statut, message, auChamp)
                }

                ResultatAppel.Injoignable -> if (nonEnvoye) {
                    signaler(EtatPage.NonEnvoye(occurrence + 1))
                    pret = autorisee(document)
                } else {
                    relireApresCoupure()
                }

                ResultatAppel.RequeteInvalide -> refuserGeste(null, null)

                is ResultatAppel.HorsContrat -> if (resultat.statut in 400..499) {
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
        }
        if (statut == 403 || statut == 404 || statut == 409) {
            lire(apresEnvoi = true)
        } else {
            pret = brouillon.page != null && service.permet(chemin, identite)
        }
    }

    private fun signaler(issue: EtatPage) {
        brouillon.dernierEnvoi = issue
        etat = issue
        occurrence++
    }

    private suspend fun publier(
        reponse: ReponsePage,
        revision: Long,
        apresSucces: Boolean = false
    ): Boolean {
        val suivante =
            withContext(Dispatchers.Default) { lecteurs[reponse.media]?.lire(reponse.octets) }
        if (revision != brouillon.revision || langue != service.revisionLangue ||
            !service.permet(chemin, identite)
        ) {
            return false
        }
        if (suivante == null) return false
        val champs = suivante.saisies
        brouillon.valeurs.keys.retainAll(champs)
        brouillon.erreurs = brouillon.erreurs.filterKeys { it in champs }
        val refusSansChamp = (brouillon.dernierEnvoi as? EtatPage.Refus)?.auChamp == true &&
            brouillon.erreurs.isEmpty()
        if (apresSucces || refusSansChamp ||
            (brouillon.envoiARelire != null && !brouillon.garderIssue)
        ) {
            brouillon.dernierEnvoi = null
        }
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
        if (langue != service.revisionLangue) return
        pret = false
        brouillon.invaliderPage()
        etat = brouillon.envoiARelire ?: EtatPage.Indisponible(message)
    }

    private fun retirer(message: String?) {
        if (langue != service.revisionLangue) return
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
