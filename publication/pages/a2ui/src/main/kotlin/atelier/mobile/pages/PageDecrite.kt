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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import atelier.mobile.moteur.SourcePages
import atelier.mobile.pages.communes.GestePage
import atelier.mobile.pages.communes.HotePage
import atelier.mobile.pages.communes.LecteurPage
import atelier.mobile.pages.communes.PagePubliee
import atelier.mobile.pages.communes.encoderGeste
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val lecteurs =
    mapOf("application/a2ui+json" to LecteurPage(::lireDocument)) + autresLecteurs

/** Affiche un chemin du menu sous le thème courant. */
@Composable
fun SourcePages.PageDecrite(
    chemin: String,
    modifier: Modifier = Modifier,
    etat: @Composable (EtatPage) -> Unit,
    ouvrir: (String) -> Unit
) = PagePubliee(lecteurs, chemin, modifier, etat, ouvrir)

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
    return encoderGeste(
        document.version,
        geste.type,
        geste.surfaceId,
        geste.componentId,
        geste.timestamp,
        JsonObject(contexte.mapValues { jsonValeur(it.value) ?: return null })
    )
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
internal fun SurfaceDistante(document: Document, hote: HotePage, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val fabrique = MaterialA2uiBasicCatalogV1Defaults
    val catalogue = remember {
        val chargements = mutableMapOf<String, Deferred<ByteArray?>>()
        materialA2uiBasicCatalogV1(
            image = fabrique.image { url, description, fit, cadre, _ ->
                ImageBornee(url, description, fit, cadre) {
                    chargements.getOrPut(url) { scope.async { hote.image(url) } }.await()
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
                        hote.ouvrir(destination)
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
    val saisie = remember { hote.saisie.mapKeys { A2uiDataPath(it.key) } }
    LaunchedEffect(moteur) {
        launch(start = CoroutineStart.UNDISPATCHED) {
            moteur.outboundEvents.collect { evenement ->
                when (evenement) {
                    is A2uiClientEventMessage -> {
                        val actives = moteur.activeSurfaces.value
                        val active = actives.singleOrNull()
                        if (active is A2uiCoreSurfaceModel) {
                            launch(start = CoroutineStart.UNDISPATCHED) {
                                agirA2ui(document, evenement, active, hote)
                            }
                        }
                    }

                    is A2uiClientErrorMessage -> if (evenement.code == "VALIDATION_FAILED") {
                        hote.refuser()
                    }
                }
            }
        }
        // Sur le fil de l’écran : rempli ailleurs pendant la première lecture, un composant
        // reste vide, car Compose ignore un changement dont personne n’a encore lu la case.
        launch { moteur.collectMessages() }
        moteur.processMessage(document.creation)
        document.donnees?.let { moteur.processMessage(it) }
        saisie.forEach { (champ, valeur) ->
            moteur.processMessage(
                A2uiUpdateDataModelMessage(document.creation.surfaceId, champ.path, valeur)
            )
        }
        snapshotFlow { hote.erreurs }.collect { erreurs ->
            val composants = document.dessin.components.map { c ->
                val message = erreurs[document.champs[c.id]?.path] ?: return@map c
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
                hote.saisir(champ.path, valeur, initial[champ])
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

private suspend fun agirA2ui(
    document: Document,
    geste: A2uiClientEventMessage,
    surface: A2uiCoreSurfaceModel,
    hote: HotePage
) {
    val source =
        document.parId[geste.componentId]?.properties?.get("action") as? Map<*, *> ?: return
    val contexte = source.contexte()
    val liaisons = contexte.mapNotNull { (cle, valeur) ->
        val chemin = liaison(valeur)?.takeIf { it.startsWith("/") } ?: return@mapNotNull null
        cle to A2uiDataPath(chemin)
    }.toMap()
    val corps = encoder(document, geste, contexte, liaisons, surface) ?: return
    hote.agir(
        GestePage(
            corps,
            liaisons.mapValues {
                it.value.path
            }
        ) { surface.dataModel[A2uiDataPath(it)] }
    )
}
