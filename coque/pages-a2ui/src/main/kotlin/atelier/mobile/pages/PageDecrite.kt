package atelier.mobile.pages

import androidx.a2ui.compose.runtime.A2uiMessageProcessor
import androidx.a2ui.compose.ui.catalog.A2uiBasicCatalogV1
import androidx.a2ui.engine.model.A2uiCoreSurfaceModel
import androidx.a2ui.model.processor.A2uiActionInterceptor
import androidx.a2ui.model.protocol.A2uiClientErrorMessage
import androidx.a2ui.model.protocol.A2uiClientEventMessage
import androidx.a2ui.model.protocol.A2uiComponentPayload
import androidx.a2ui.model.protocol.A2uiDataPath
import androidx.a2ui.model.protocol.A2uiExecutionContext
import androidx.a2ui.model.protocol.A2uiFunctionCallAction
import androidx.a2ui.model.protocol.A2uiUpdateComponentsMessage
import androidx.a2ui.model.protocol.A2uiUpdateDataModelMessage
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.a2ui.A2uiSurface
import androidx.compose.material3.a2ui.catalog.MaterialA2uiBasicCatalogV1Defaults
import androidx.compose.material3.a2ui.catalog.materialA2uiBasicCatalogV1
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Affiche un chemin du menu sous le thème courant. */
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
        val memoire = remember(vue) {
            val proprietaire = requireNotNull(vue.findViewTreeViewModelStoreOwner())
            val fabrique = viewModelFactory { initializer { BrouillonsPages() } }
            val brouillons = ViewModelProvider.create(
                proprietaire,
                fabrique
            )[BrouillonsPages::class]
            PageEnMemoire(pagesAtelier, chemin, courant, brouillons.obtenir(this, courant, chemin))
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
                SurfaceDistante(document, memoire, modifier, {
                    vie.currentState.isAtLeast(Lifecycle.State.STARTED)
                }, ouvrir)
            }
        }
    }
}

private class PageEnMemoire(
    private val service: PagesAtelier,
    private val chemin: String,
    private val identite: Long,
    val brouillon: BrouillonPage
) {
    private val verrou = brouillon.verrou
    var page by mutableStateOf<Document?>(null)
        private set
    var retirer by mutableStateOf(false)
        private set
    private var pret = false

    private fun autorisee(document: Document) =
        page === document && service.permet(chemin, identite)

    suspend fun image(document: Document, url: String): ByteArray? {
        if (!autorisee(document)) return null
        val reponse = service.image(chemin, identite, url)
        return (reponse as? ResultatAppel.Succes)?.valeur?.takeIf { autorisee(document) }
    }

    fun naviguer(document: Document, destination: String, ouvrir: (String) -> Unit) {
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

    suspend fun agir(
        document: Document,
        geste: A2uiClientEventMessage,
        surface: A2uiCoreSurfaceModel
    ) {
        if (!pret || !autorisee(document) || !verrou.tryLock()) return
        try {
            val champs = document.champs.values.toSet()
            val source =
                document.parId[geste.componentId]?.properties?.get("action") as? Map<*, *> ?: return
            val contexte = source.contexte()
            val liaisons = contexte.mapNotNull { (cle, valeur) ->
                val chemin =
                    liaison(valeur)?.takeIf { it.startsWith("/") } ?: return@mapNotNull null
                cle to A2uiDataPath(chemin)
            }.toMap()
            val envoyees = liaisons.values.filter {
                it in champs
            }.associateWith { surface.dataModel[it] }
            val corps = encoder(document, geste, contexte, liaisons, surface) ?: return
            pret = false
            when (val resultat = service.agir(chemin, identite, corps)) {
                is ResultatAppel.Succes -> {
                    envoyees.forEach { (champ, envoye) ->
                        val valeur = surface.dataModel[champ]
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
                                liaisons[pointeur.removePrefix("/action/context/")]
                            } else {
                                A2uiDataPath(pointeur)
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

    private suspend fun publier(octets: ByteArray, relireSiInvalide: Boolean = false) {
        val suivante = withContext(Dispatchers.Default) { lireDocument(octets) }
        if (!service.permet(chemin, identite)) {
            retirer(ResultatAppel.DroitManquant)
            return
        }
        if (suivante == null) {
            if (relireSiInvalide) lire() else masquer()
            return
        }
        val champs = suivante.champs.values.toSet()
        brouillon.valeurs.keys.retainAll(champs)
        brouillon.erreurs = brouillon.erreurs.filterKeys { it in champs }
        page = suivante
        pret = true
        retirer = false
    }

    fun refuser(document: Document) {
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

internal fun encoder(
    document: Document,
    geste: A2uiClientEventMessage,
    source: Map<String, Any?>,
    liaisons: Map<String, A2uiDataPath>,
    surface: A2uiCoreSurfaceModel
): String? {
    // Alpha03 vide tout le contexte lorsqu’une liaison vaut null.
    val contexte = if (geste.context.isEmpty() && liaisons.isNotEmpty()) {
        val resolues = liaisons.mapValues { (_, chemin) ->
            val valeur = surface.dataModel[chemin]
            if (valeur == null && !document.donnees?.value.contient(chemin)) return null
            valeur
        }
        source.mapValues { (cle, valeur) -> if (cle in resolues) resolues[cle] else valeur }
    } else {
        geste.context
    }
    if (contexte.keys != source.keys) return null
    return buildJsonObject {
        put("version", document.version)
        put(
            "action",
            buildJsonObject {
                put("name", geste.type)
                put("surfaceId", geste.surfaceId)
                put("sourceComponentId", geste.componentId)
                put("timestamp", Instant.ofEpochMilli(geste.timestamp).toString())
                put(
                    "context",
                    JsonObject(
                        contexte.mapValues {
                            jsonValeur(it.value) ?: return null
                        }
                    )
                )
            }
        )
    }.toString()
}

private fun jsonValeur(valeur: Any?) = when (valeur) {
    null -> JsonNull

    is String -> JsonPrimitive(valeur)

    is Boolean -> JsonPrimitive(valeur)

    is Number -> valeur.takeIf { it.toDouble().isFinite() }?.let(::JsonPrimitive)

    is List<*> -> if (valeur.all {
            it is String
        }
    ) {
        JsonArray(valeur.map { JsonPrimitive(it as String) })
    } else {
        null
    }

    else -> null
}

@Composable
private fun SurfaceDistante(
    document: Document,
    memoire: PageEnMemoire,
    modifier: Modifier,
    auPremierPlan: () -> Boolean,
    ouvrir: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val ouvrirCourant by rememberUpdatedState(ouvrir)
    val fabrique = MaterialA2uiBasicCatalogV1Defaults
    val catalogue = remember {
        val chargements = mutableMapOf<String, Deferred<ByteArray?>>()
        materialA2uiBasicCatalogV1(
            image = fabrique.image { url, description, fit, cadre, _ ->
                ImageBornee(url, description, fit, cadre) {
                    chargements.getOrPut(url) {
                        scope.async { memoire.image(document, url) }
                    }.await()
                }
            },
            video = fabrique.video { _, _, _ -> },
            audioPlayer = fabrique.audioPlayer { _, _, _, _ -> },
            functions = object : A2uiBasicCatalogV1.Functions {
                override fun openUrl(url: String, executionContext: A2uiExecutionContext) = Unit
            },
            button = BoutonDansLaLigne
        )
    }
    val moteur = remember(catalogue) {
        val naviguer = A2uiActionInterceptor { action ->
            if (action is A2uiFunctionCallAction) {
                val destination = action.args["url"] as? String
                if (action.functionName == "openUrl" && destination != null) {
                    scope.launch {
                        if (auPremierPlan()) memoire.naviguer(document, destination, ouvrirCourant)
                    }
                }
                null
            } else {
                action
            }
        }
        A2uiMessageProcessor(listOf(catalogue), listOf(naviguer))
    }
    val surfaces by moteur.activeSurfaces.collectAsState()
    val surface = surfaces.singleOrNull() as? A2uiCoreSurfaceModel
    val brouillon = memoire.brouillon
    val saisie = remember { brouillon.valeurs.toMap() }
    LaunchedEffect(moteur) {
        launch(start = CoroutineStart.UNDISPATCHED) {
            moteur.outboundEvents.collect { evenement ->
                when (evenement) {
                    is A2uiClientEventMessage -> if (auPremierPlan()) {
                        val actives = moteur.activeSurfaces.value
                        val active = actives.singleOrNull() as? A2uiCoreSurfaceModel
                        if (active != null) {
                            launch(start = CoroutineStart.UNDISPATCHED) {
                                memoire.agir(document, evenement, active)
                            }
                        }
                    }

                    is A2uiClientErrorMessage -> if (evenement.code == "VALIDATION_FAILED") {
                        memoire.refuser(document)
                    }
                }
            }
        }
        launch(Dispatchers.Default) { moteur.collectMessages() }
        moteur.processMessage(document.creation)
        document.donnees?.let { moteur.processMessage(it) }
        saisie.forEach { (champ, valeur) ->
            moteur.processMessage(
                A2uiUpdateDataModelMessage(document.creation.surfaceId, champ.path, valeur)
            )
        }
        snapshotFlow { brouillon.erreurs }.collect { erreurs ->
            val composants = document.dessin.components.map { c ->
                val message = erreurs[document.champs[c.id]] ?: return@map c
                val checks = listOf(mapOf("condition" to false, "message" to message)) +
                    (c.properties["checks"] as? List<*>).orEmpty()
                A2uiComponentPayload(c.id, c.type, c.properties + ("checks" to checks))
            }
            moteur.processMessage(
                A2uiUpdateComponentsMessage(document.creation.surfaceId, composants)
            )
        }
    }
    if (surface == null) return

    LaunchedEffect(surface) {
        val champs = document.champs.values.toSet()
        val valeurs = surface.dataModel
        val initial = champs.associateWith { champ -> document.donnees?.value.valeur(champ) }
        val precedentes = initial.toMutableMap().apply { putAll(saisie) }
        snapshotFlow { champs.associateWith { valeurs[it] } }.collect { valeursLues ->
            for ((champ, valeur) in valeursLues) {
                if (valeur == null || valeur == precedentes[champ]) continue
                precedentes[champ] = valeur
                brouillon.erreurs = brouillon.erreurs - champ
                if (valeur == initial[champ]) {
                    brouillon.valeurs.remove(champ)
                } else {
                    brouillon.valeurs[champ] = valeur
                }
            }
        }
    }
    val cadre = if (document.parId["root"]?.type == "List") {
        val fenetre = LocalWindowInfo.current.containerDpSize
        modifier.widthIn(max = fenetre.width).heightIn(max = fenetre.height)
    } else {
        modifier
    }
    A2uiSurface(surface, cadre, loadingContent = {}, errorContent = {}, transitionSpec = null)
}
