package atelier.mobile.pages.divkit

import android.util.JsonReader
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import atelier.mobile.pages.communes.GestePage
import atelier.mobile.pages.communes.HotePage
import atelier.mobile.pages.communes.PageLue
import atelier.mobile.pages.communes.bornerJson
import atelier.mobile.pages.communes.decoderPng
import atelier.mobile.pages.communes.encoderGeste
import coil3.ComponentRegistry
import coil3.Uri
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import com.yandex.div.compose.DivContext
import com.yandex.div.compose.DivView
import com.yandex.div.compose.actions.DivActionData
import com.yandex.div.compose.actions.DivActionHandlingContext
import com.yandex.div.compose.actions.DivActionSource
import com.yandex.div.compose.actions.DivCustomActionData
import com.yandex.div.compose.actions.DivExternalActionHandler
import com.yandex.div.compose.divConfiguration
import com.yandex.div.compose.images.ImageLoaderConfiguration
import com.yandex.div.core.expression.variables.DivVariableController
import com.yandex.div.data.DivParsingEnvironment
import com.yandex.div.data.Variable
import com.yandex.div.json.ParsingErrorLogger
import com.yandex.div.json.expressions.ExpressionResolver
import com.yandex.div2.DivData
import com.yandex.div2.DivVariable
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONArray
import org.json.JSONObject

private val chemin = Regex("/(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_-]+")
private val png = Regex("/pages/images/[A-Za-z0-9_-]{1,64}\\.png")

fun lireDivkit(octets: ByteArray): PageLue? = try {
    require(octets.size <= 16 * 1024)
    val texte = octets.decodeToString(throwOnInvalidSequence = true)
    JsonReader(texte.reader()).use { bornerJson(it) }
    val champs = mutableSetOf<String>()
    var blocs = 0
    fun visiter(v: Any?) {
        when (v) {
            is JSONArray -> repeat(v.length()) { visiter(v.get(it)) }

            is JSONObject -> {
                if (v.has("type")) require(++blocs <= 128)
                listOf("text_variable", "raw_text_variable").forEach { cle ->
                    (v.opt(cle) as? String)?.let(champs::add)
                }
                v.keys().forEach { visiter(v.get(it)) }
            }
        }
    }
    val objet = JSONObject(texte).also(::visiter)
    val env = DivParsingEnvironment(ParsingErrorLogger { erreur -> throw erreur })
    val variables = linkedMapOf<String, String>()
    // Les variables de texte vivent chez l’hôte pour restaurer la saisie.
    objet.optJSONArray("variables")?.let { tableau ->
        val locales = JSONArray()
        repeat(tableau.length()) { indice ->
            val valeur = tableau.getJSONObject(indice)
            val variable = DivVariable(env, valeur)
            if (variable is DivVariable.Str) {
                variables[variable.value.name] =
                    variable.value.value.evaluate(ExpressionResolver.EMPTY)
            } else {
                locales.put(valeur)
            }
        }
        objet.put("variables", locales)
    }
    Carte(DivData(env, objet), variables, champs.intersect(variables.keys))
} catch (_: Exception) {
    null
}

internal suspend fun chargerImage(hote: HotePage, url: String) =
    if (png.matches(url)) hote.image(url)?.let { decoderPng(it) } else null

internal fun ouvrirLien(hote: HotePage, source: DivActionSource, url: String) =
    url.takeIf { source == DivActionSource.TAP && chemin.matches(it) }?.let(hote::ouvrir)

internal fun gesteDivkit(
    origine: DivActionSource,
    source: String?,
    payload: JSONObject?,
    surface: String,
    champs: Set<String>,
    lire: (String) -> String?
): GestePage? {
    if (origine != DivActionSource.TAP || source == null || payload == null) return null
    val nom = payload.opt("name") as? String ?: return null
    val valeurs = payload.optJSONObject("context") ?: return null
    val liaisons = valeurs.keys().asSequence().associateWith { cle ->
        if (cle !in champs || valeurs.optString(cle) != "@{$cle}") return null
        "/$cle"
    }
    val contexte = liaisons.mapValues { JsonPrimitive(lire(it.value) ?: return null) }
    val corps =
        encoderGeste("v0.9", nom, surface, source, System.currentTimeMillis(), JsonObject(contexte))
    return GestePage(corps, liaisons, lire)
}

private class Carte(
    val carte: DivData,
    val variables: Map<String, String>,
    val champs: Set<String>
) : PageLue {
    override val saisies = champs.mapTo(mutableSetOf()) { "/$it" }

    @Composable
    override fun Afficher(hote: HotePage, modifier: Modifier) {
        val contexte = LocalContext.current
        val scope = rememberCoroutineScope()
        val erreurs = hote.erreurs
        val theme = MaterialTheme.colorScheme
        val corps = MaterialTheme.typography.bodyLarge.fontSize.value.toLong()
        val titre = MaterialTheme.typography.titleLarge.fontSize.value.toLong()
        val couleurs = mapOf(
            "Encre" to theme.onSurface,
            "Fond" to theme.surface,
            "Accent" to theme.primary,
            "SurAccent" to theme.onPrimary,
            "Erreur" to theme.error,
            "Contour" to theme.outline
        )
        val controleur = remember {
            DivVariableController().apply {
                couleurs.forEach { (nom, valeur) ->
                    declare(Variable.ColorVariable("atelier$nom", valeur.toArgb()))
                }
                declare(Variable.IntegerVariable("atelierCorps", corps))
                declare(Variable.IntegerVariable("atelierTitre", titre))
                variables.forEach { (nom, defaut) ->
                    val chemin = "/$nom"
                    val variable = Variable.StringVariable(
                        nom,
                        hote.saisie[chemin] as? String ?: defaut
                    )
                    declare(variable)
                    if (nom in champs) {
                        variable.addObserver { hote.saisir(chemin, it.getValue(), defaut) }
                        declare(Variable.StringVariable("${nom}Erreur", ""))
                    }
                }
            }
        }
        val configuration = remember(controleur) {
            divConfiguration {
                variableController = controleur
                imageLoaderConfiguration = object : ImageLoaderConfiguration {
                    override fun applyComponents(builder: ComponentRegistry.Builder) {
                        builder.add(
                            Fetcher.Factory<Uri> { adresse, _, _ ->
                                Fetcher {
                                    val bitmap = chargerImage(hote, adresse.toString())
                                        ?: error("Image indisponible")
                                    ImageFetchResult(bitmap.asImage(), false, DataSource.MEMORY)
                                }
                            }
                        )
                    }
                }
                actionHandler = object : DivExternalActionHandler {
                    override fun handle(context: DivActionHandlingContext, action: DivActionData) {
                        action.url?.let { ouvrirLien(hote, action.source, it.toString()) }
                    }

                    override fun handleCustomAction(
                        context: DivActionHandlingContext,
                        action: DivCustomActionData
                    ) {
                        val geste =
                            gesteDivkit(
                                action.source,
                                action.id,
                                action.payload,
                                carte.logId,
                                champs
                            ) { champ ->
                                controleur.get(champ.removePrefix("/"))?.getValue() as? String
                            } ?: return
                        scope.launch(start = CoroutineStart.UNDISPATCHED) { hote.agir(geste) }
                    }
                }
            }
        }
        val div = remember(contexte, configuration) { DivContext(contexte, configuration) }
        SideEffect {
            couleurs.forEach { (nom, couleur) ->
                val variable = controleur.get("atelier$nom") as? Variable.ColorVariable
                variable?.set("#%08X".format(couleur.toArgb()))
            }
            champs.forEach { nom ->
                val variable = controleur.get("${nom}Erreur") as? Variable.StringVariable
                variable?.set(erreurs["/$nom"].orEmpty())
            }
        }
        CompositionLocalProvider(LocalContext provides div) { DivView(carte, modifier) }
    }
}
