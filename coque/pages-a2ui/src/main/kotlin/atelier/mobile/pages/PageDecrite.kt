package atelier.mobile.pages

import androidx.a2ui.compose.runtime.A2uiMessageParser
import androidx.a2ui.compose.runtime.A2uiMessageProcessor
import androidx.a2ui.compose.ui.catalog.A2uiBasicCatalogV1
import androidx.a2ui.engine.model.A2uiCoreSurfaceModel
import androidx.a2ui.model.protocol.A2uiClientEventMessage
import androidx.a2ui.model.protocol.A2uiComponentPayload
import androidx.a2ui.model.protocol.A2uiDataPath
import androidx.a2ui.model.protocol.A2uiExecutionContext
import androidx.a2ui.model.protocol.A2uiServerToClientMessage
import androidx.a2ui.model.protocol.A2uiUpdateComponentsMessage
import androidx.a2ui.model.protocol.A2uiUpdateDataModelMessage
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.a2ui.A2uiSurface
import androidx.compose.material3.a2ui.catalog.MaterialA2uiBasicCatalogV1Defaults
import androidx.compose.material3.a2ui.catalog.materialA2uiBasicCatalogV1
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.UriHandler
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import atelier.mobile.moteur.PagesAtelier
import atelier.mobile.moteur.ResultatAppel
import atelier.mobile.moteur.Service
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Affiche un chemin du menu sous le thème courant. [ouvrir] utilise le navigateur de l’application. */
@Composable
fun Service.PageDecrite(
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
        val brouillons = remember(vue) {
            val proprietaire = requireNotNull(vue.findViewTreeViewModelStoreOwner())
            val fabrique = viewModelFactory { initializer { BrouillonsPages() } }
            ViewModelProvider.create(proprietaire, fabrique)[BrouillonsPages::class]
        }
        val memoire = remember(brouillons) {
            val brouillon = brouillons.obtenir(this, courant, chemin)
            PageEnMemoire(pagesAtelier, chemin, courant, brouillon)
        }
        val vie = LocalLifecycleOwner.current.lifecycle
        val ouvrirCourant by rememberUpdatedState(ouvrir)
        LaunchedEffect(memoire, vie) {
            vie.repeatOnLifecycle(Lifecycle.State.STARTED) {
                pagesAtelier.signal.collect { memoire.relire() }
            }
        }
        if (memoire.retirer) LaunchedEffect(memoire) { replier() }

        val version = memoire.page
        if (version != null) {
            key(version) {
                SurfaceDistante(
                    version,
                    memoire,
                    modifier,
                    { vie.currentState.isAtLeast(Lifecycle.State.STARTED) },
                    ouvrirCourant
                )
            }
        }
    }
}

private class PagePreparee(
    val document: Document,
    val messages: List<A2uiServerToClientMessage>,
    val composants: A2uiUpdateComponentsMessage
)

private suspend fun preparer(octets: ByteArray): PagePreparee? = withContext(Dispatchers.Default) {
    withTimeoutOrNull(3_000) {
        try {
            val document = lireDocument(octets)
            val parseur = A2uiMessageParser()
            val messages = document.messages.map(parseur::parse)
            require(messages.all { it.surfaceId == document.surface })
            PagePreparee(
                document,
                messages.dropLast(1),
                messages.last() as A2uiUpdateComponentsMessage
            )
        } catch (annulation: CancellationException) {
            throw annulation
        } catch (_: Exception) {
            null
        }
    }
}

private class PageEnMemoire(
    private val service: PagesAtelier,
    private val chemin: String,
    private val identite: Long,
    private val saisieEnCours: BrouillonPage
) {
    private val verrou = Mutex()
    private val brouillon get() = saisieEnCours.valeurs
    var page by mutableStateOf<PagePreparee?>(null)
        private set
    var erreurs: Map<String, String>
        get() = saisieEnCours.erreurs
        private set(valeur) {
            saisieEnCours.erreurs = valeur
        }
    var retirer by mutableStateOf(false)
        private set
    private var pret = false

    fun saisie(document: Document): Map<String, Any> = brouillon.filterKeys {
        document.saisieValide(it, brouillon[it])
    }

    fun saisir(version: PagePreparee, valeurs: Map<String, Any>) {
        if (page !== version || !service.permet(chemin, identite)) return
        valeurs.forEach { (champ, valeur) ->
            if (!version.document.saisieValide(champ, valeur)) return@forEach
            erreurs = erreurs - champ
            if (scalaire(valeur) == version.document.donnees[champ]) {
                brouillon.remove(champ)
            } else {
                brouillon[champ] = valeur
            }
        }
    }

    suspend fun image(version: PagePreparee, ressource: String): ByteArray? {
        if (page !== version || !cheminImage(ressource)) return null
        val reponse = service.image(chemin, identite, ressource, limite("octetsImage"))
        return (reponse as? ResultatAppel.Succes)?.valeur?.takeIf {
            page === version && service.permet(chemin, identite)
        }
    }

    fun naviguer(version: PagePreparee, destination: String, ouvrir: (String) -> Unit) {
        if (page === version && pret && !verrou.isLocked &&
            destination in version.document.destinations && cheminLocal(destination) &&
            service.permet(chemin, identite) && service.permet(destination, identite)
        ) {
            ouvrir(destination)
        }
    }

    suspend fun relire() = verrou.withLock { lire() }

    private suspend fun lire() {
        when (val resultat = service.lire(chemin, identite)) {
            is ResultatAppel.Succes -> publier(preparer(resultat.valeur))
            ResultatAppel.Injoignable -> Unit
            else -> retirer(resultat)
        }
    }

    suspend fun agir(
        version: PagePreparee,
        evenement: A2uiClientEventMessage,
        valeurs: (String) -> Any?
    ) {
        if (page !== version || !pret || !service.permet(chemin, identite) ||
            !verrou.tryLock()
        ) {
            return
        }
        try {
            val (geste, message) = message(version.document, evenement, valeurs) ?: return
            val envoyees = geste.liaisons.values.associateWith(valeurs)
            pret = false
            when (val resultat = service.agir(chemin, identite, message)) {
                is ResultatAppel.Succes -> {
                    envoyees.forEach { (champ, ancienne) ->
                        val actuelle = valeurs(champ)
                        if (actuelle == ancienne) {
                            brouillon.remove(champ)
                        } else if (actuelle != null &&
                            version.document.saisieValide(champ, actuelle)
                        ) {
                            brouillon[champ] = actuelle
                        }
                    }
                    erreurs = emptyMap()
                    val suivante = preparer(resultat.valeur)
                    if (suivante != null) publier(suivante) else lire()
                }

                is ResultatAppel.Refus -> if (resultat.statut == 422) {
                    if (!service.permet(chemin, identite)) return
                    erreurs = resultat.champs.mapNotNull { erreur ->
                        val pointeur = erreur.champ.removePrefix("#")
                        val champ = if (pointeur.startsWith("/action/context/")) {
                            geste.liaisons[pointeur.removePrefix("/action/context/")]
                        } else {
                            pointeur
                        }
                        if (champ in version.document.champs &&
                            erreur.message.length <= MAX_TEXTE
                        ) {
                            requireNotNull(champ) to erreur.message
                        } else {
                            null
                        }
                    }.toMap()
                    pret = true
                } else if (resultat.statut >= 500) {
                    lire()
                } else {
                    retirer(resultat)
                }

                ResultatAppel.Injoignable -> lire()

                is ResultatAppel.HorsContrat -> if (resultat.statut in setOf(401, 403, 404, 406)) {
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

    private suspend fun publier(suivante: PagePreparee?) {
        if (suivante == null || !service.permet(chemin, identite)) {
            retirer(ResultatAppel.DroitManquant)
            return
        }
        brouillon.entries.removeAll { (cle, valeur) ->
            !suivante.document.saisieValide(cle, valeur)
        }
        erreurs = erreurs.filterKeys { it in suivante.document.champs }
        page = suivante
        pret = true
        retirer = false
    }

    private suspend fun retirer(resultat: ResultatAppel<*, *>) {
        // Une page refusée ne réapparaît qu’après une nouvelle lecture autorisée.
        pret = false
        page = null
        erreurs = emptyMap()
        brouillon.clear()
        val statut = when (resultat) {
            is ResultatAppel.Refus -> resultat.statut
            is ResultatAppel.HorsContrat -> resultat.statut
            else -> null
        }
        if (statut in setOf(403, 404, 406)) service.relireSession()
        retirer = true
    }
}

private fun scalaire(valeur: Any?): JsonElement? = when (valeur) {
    null -> JsonNull

    is String -> valeur.takeIf { it.length <= MAX_TEXTE }?.let(::JsonPrimitive)

    is Boolean -> JsonPrimitive(valeur)

    is Number -> valeur.takeIf { it.toDouble().isFinite() }?.let(::JsonPrimitive)

    is List<*> -> if (valeur.size <= limite("choix") &&
        valeur.all { it is String && it.length <= MAX_TEXTE }
    ) {
        JsonArray(valeur.map { JsonPrimitive(it as String) })
    } else {
        null
    }

    else -> null
}

internal fun message(
    document: Document,
    evenement: A2uiClientEventMessage,
    valeurs: (String) -> Any?
): Pair<Geste, String>? {
    val geste = document.gestes[evenement.componentId] ?: return null
    if (evenement.surfaceId != document.surface || evenement.type != geste.nom ||
        evenement.clientDataModel != null ||
        evenement.context.keys.any { it !in geste.liaisons && it !in geste.constantes }
    ) {
        return null
    }

    // Alpha03 renvoie un contexte vide si une liaison explicite vaut null.
    // Le modèle validé distingue cette valeur d’une liaison absente.
    val contexte = geste.constantes.toMutableMap<String, JsonElement>()
    for ((cle, chemin) in geste.liaisons) {
        val valeur = when {
            evenement.context.containsKey(cle) -> evenement.context[cle]

            document.donnees[chemin] == JsonNull -> valeurs(chemin)

            evenement.context.isEmpty() &&
                geste.liaisons.values.any { document.donnees[it] == JsonNull } ->
                valeurs(chemin)

            else -> return null
        }
        contexte[cle] = scalaire(valeur) ?: return null
    }
    return geste to buildJsonObject {
        put("version", document.version)
        put(
            "action",
            buildJsonObject {
                put("name", geste.nom)
                put("surfaceId", document.surface)
                put("sourceComponentId", geste.source ?: evenement.componentId)
                put("timestamp", Instant.ofEpochMilli(evenement.timestamp).toString())
                put("context", JsonObject(contexte))
            }
        )
    }.toString()
}

@Composable
private fun SurfaceDistante(
    version: PagePreparee,
    memoire: PageEnMemoire,
    modifier: Modifier,
    auPremierPlan: () -> Boolean,
    ouvrir: (String) -> Unit
) {
    val document = version.document
    val scope = rememberCoroutineScope()
    val ouvrirCourant by rememberUpdatedState(ouvrir)
    val catalogue = remember {
        val chargements = mutableMapOf<String, Deferred<ByteArray?>>()
        materialA2uiBasicCatalogV1(
            image = MaterialA2uiBasicCatalogV1Defaults.image { url, description, fit, cadre, _ ->
                ImageBornee(url, description, fit, cadre) {
                    val fichier = chargements.getOrPut(url) {
                        scope.async { memoire.image(version, url) }
                    }
                    fichier.await()
                }
            },
            video = MaterialA2uiBasicCatalogV1Defaults.video { _, _, _ -> },
            audioPlayer = MaterialA2uiBasicCatalogV1Defaults.audioPlayer { _, _, _, _ -> },
            functions = object : A2uiBasicCatalogV1.Functions {
                override fun email(value: String, executionContext: A2uiExecutionContext): Boolean =
                    value.length <= 254 && super.email(value, executionContext)

                override fun openUrl(url: String, executionContext: A2uiExecutionContext) {
                    scope.launch {
                        if (auPremierPlan()) memoire.naviguer(version, url, ouvrirCourant)
                    }
                }
            },
            textField = ChampTexteBorne
        )
    }
    val moteur = remember(catalogue) { A2uiMessageProcessor(listOf(catalogue)) }
    val surfaces by moteur.activeSurfaces.collectAsState()
    val surface = surfaces.singleOrNull() as? A2uiCoreSurfaceModel
    val saisie = remember { memoire.saisie(document) }
    LaunchedEffect(moteur) {
        launch(Dispatchers.Default) { moteur.collectMessages() }
        version.messages.forEach { message ->
            if (message is A2uiUpdateDataModelMessage && saisie.isNotEmpty()) {
                @Suppress("UNCHECKED_CAST")
                var modele = message.value as Map<String, Any?>
                saisie.forEach { (chemin, valeur) ->
                    modele = remplacer(modele, chemin.removePrefix("/").split('/'), valeur)
                }
                moteur.processMessage(A2uiUpdateDataModelMessage(document.surface, "/", modele))
            } else {
                moteur.processMessage(message)
            }
        }
        moteur.outboundEvents.collect { evenement ->
            if (evenement is A2uiClientEventMessage && auPremierPlan()) {
                val cours = moteur.activeSurfaces.value.singleOrNull() as? A2uiCoreSurfaceModel
                if (cours != null) {
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        memoire.agir(version, evenement) { cours.dataModel[A2uiDataPath(it)] }
                    }
                }
            }
        }
    }
    val erreurs = memoire.erreurs
    LaunchedEffect(moteur, erreurs) {
        val composants = version.composants.components.map { composant ->
            val champ = document.champsParComposant[composant.id]
            val message = erreurs[champ] ?: return@map composant
            A2uiComponentPayload(
                composant.id,
                composant.type,
                composant.properties +
                    (
                        "checks" to (
                            listOf(mapOf("condition" to false, "message" to message)) +
                                (composant.properties["checks"] as? List<*>).orEmpty()
                            )
                        )
            )
        }
        moteur.processMessage(A2uiUpdateComponentsMessage(document.surface, composants))
    }
    if (surface == null) return

    LaunchedEffect(surface) {
        val precedentes = document.champs.keys.associateWith {
            saisie[it]?.let(::scalaire) ?: document.donnees.getValue(it)
        }.toMutableMap()
        snapshotFlow {
            document.champs.keys.mapNotNull { chemin ->
                surface.dataModel[A2uiDataPath(chemin)]?.let { chemin to it }
            }.toMap()
        }.collect { actuelles ->
            val modifications = actuelles.filter { (cle, valeur) ->
                precedentes[cle] !=
                    scalaire(valeur)
            }
            modifications.forEach { (cle, valeur) ->
                scalaire(valeur)?.let { precedentes[cle] = it }
            }
            memoire.saisir(version, modifications)
        }
    }
    val cadre = if (document.listeEnRacine) {
        val fenetre = LocalWindowInfo.current.containerDpSize
        modifier.widthIn(max = fenetre.width).heightIn(max = fenetre.height)
    } else {
        modifier
    }
    CompositionLocalProvider(LocalUriHandler provides LiensFermes) {
        A2uiSurface(surface, cadre, loadingContent = {
        }, errorContent = {}, transitionSpec = null)
    }
}

private fun remplacer(
    modele: Map<String, Any?>,
    segments: List<String>,
    valeur: Any
): Map<String, Any?> {
    val cle = segments.first()
    if (segments.size == 1) return modele + (cle to valeur)
    @Suppress("UNCHECKED_CAST")
    val enfant = modele.getValue(cle) as Map<String, Any?>
    return modele + (cle to remplacer(enfant, segments.drop(1), valeur))
}

private object LiensFermes : UriHandler {
    override fun openUri(uri: String) = Unit
}
