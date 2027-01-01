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
import com.yandex.div2.DivData
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONArray
import org.json.JSONObject

private val identifiant = Regex("[A-Za-z][A-Za-z0-9_]{0,47}")
private val chemin = Regex("/(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_-]+")
private val png = Regex("/pages/images/[A-Za-z0-9_-]{1,64}\\.png")
private val vues = setOf("container", "input", "image", "text")
private val types = vues + (
    "string fixed_length fixed match_parent wrap_content solid custom button edit_text header auto"
    ).split(' ')
private val proprietes = """
    log_id states state_id div variables type value name id items orientation text text_color
    font_size font_size_unit hint_color hint_text keyboard_type max_length max_visible_lines
    text_variable mask raw_text_variable pattern pattern_elements key regex width height unit
    margins paddings left top right bottom background color visibility actions typed payload url
    context accessibility description state_description mode image_url scale
""".trim().split(Regex("\\s+")).toSet()

fun lireDivkit(octets: ByteArray): PageLue? = try {
    require(octets.size <= 16 * 1024)
    val texte = octets.decodeToString(throwOnInvalidSequence = true)
    JsonReader(texte.reader()).use { bornerJson(it) }
    val objet = JSONObject(texte)
    val variables = linkedMapOf<String, String>()
    val champs = linkedSetOf<String>()
    var blocs = 0
    fun visiter(v: Any?, cle: String = "") {
        when (v) {
            is JSONArray -> repeat(v.length()) { visiter(v.get(it), cle) }

            is JSONObject -> {
                if (cle == "context") return
                require(v.keys().asSequence().all { it in proprietes })
                val type = v.optString("type")
                require(!v.has("type") || type in types)
                if (type in vues) require(++blocs <= 128)
                if (type == "string") {
                    val nom = v.getString("name")
                    require(cle == "variables" && identifiant.matches(nom))
                    require(!nom.startsWith("atelier") && !nom.endsWith("Erreur"))
                    require(variables.put(nom, v.getString("value")) == null)
                }
                if (type == "input") {
                    require(v.optInt("max_length") in 1..240)
                    require(
                        v.optString("keyboard_type") in setOf("single_line_text", "phone", "number")
                    )
                    champs.add(v.getString("text_variable"))
                    v.optJSONObject("mask")?.let {
                        require(it.getString("pattern").matches(Regex("(?=.{3,24}$)9+(?:[ -]9+)+")))
                        val motif = it.getJSONArray("pattern_elements").getJSONObject(0)
                        require(
                            it.getJSONArray("pattern_elements").length() == 1 &&
                                motif.getString("regex") == "[0-9]"
                        )
                        champs.add(it.getString("raw_text_variable"))
                    }
                }
                if (v.has("variables")) require(v === objet)
                if (v.has("image_url")) {
                    require(type == "image" && png.matches(v.getString("image_url")))
                }
                if (v.has("url")) require(cle == "actions" && chemin.matches(v.getString("url")))
                if (v.has("actions")) {
                    require(
                        type in setOf("text", "image") && v.getJSONArray("actions").length() == 1
                    )
                }
                v.keys().forEach { nom -> visiter(v.get(nom), nom) }
            }

            is Number -> require(v.toDouble() in 0.0..2048.0)
        }
    }
    visiter(objet)
    require(objet.getJSONArray("states").length() == 1 && variables.keys.containsAll(champs))
    require(identifiant.matches(objet.getString("log_id")))
    // DivKit lit les variables modifiables dans le contrôleur de l’hôte.
    objet.remove("variables")
    val carte = DivData(DivParsingEnvironment(ParsingErrorLogger { erreur -> throw erreur }), objet)
    Carte(carte, variables, champs, objet.getString("log_id"))
} catch (_: Exception) {
    null
}

private class Carte(
    val carte: DivData,
    val variables: Map<String, String>,
    val champs: Set<String>,
    val surface: String
) : PageLue {
    override val saisies = champs.mapTo(mutableSetOf()) { "/$it" }

    @Composable
    override fun Afficher(hote: HotePage, modifier: Modifier) {
        val contexte = LocalContext.current
        val scope = rememberCoroutineScope()
        val erreurs = hote.erreurs
        val theme = MaterialTheme.colorScheme
        val typo = MaterialTheme.typography
        val couleurs = mapOf(
            "Encre" to theme.onSurface,
            "Fond" to theme.surface,
            "Accent" to theme.primary,
            "SurAccent" to theme.onPrimary,
            "Erreur" to theme.error,
            "Contour" to theme.outline
        )
        val tailles = mapOf(
            "Corps" to typo.bodyLarge.fontSize.value,
            "Titre" to typo.titleLarge.fontSize.value
        )
        val controleur = remember {
            DivVariableController().apply {
                couleurs.forEach { (nom, valeur) ->
                    declare(Variable.ColorVariable("atelier$nom", valeur.toArgb()))
                }
                tailles.forEach { (nom, valeur) ->
                    declare(Variable.IntegerVariable("atelier$nom", valeur.toLong()))
                }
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
                                    val url = adresse.toString()
                                    require(png.matches(url))
                                    val bitmap =
                                        hote.image(url)?.let { decoderPng(it) }
                                            ?: error("Image indisponible")
                                    ImageFetchResult(bitmap.asImage(), false, DataSource.MEMORY)
                                }
                            }
                        )
                    }
                }
                actionHandler = object : DivExternalActionHandler {
                    override fun handle(context: DivActionHandlingContext, action: DivActionData) {
                        val url = action.url?.toString() ?: return
                        if (action.source == DivActionSource.TAP &&
                            chemin.matches(url)
                        ) {
                            hote.ouvrir(url)
                        }
                    }

                    override fun handleCustomAction(
                        context: DivActionHandlingContext,
                        action: DivCustomActionData
                    ) {
                        if (action.source != DivActionSource.TAP) return
                        val source = action.id?.takeIf(identifiant::matches) ?: return
                        val payload = action.payload ?: return
                        val nom =
                            payload.optString("name").takeIf(identifiant::matches) ?: return
                        val valeurs = payload.optJSONObject("context") ?: return
                        val liaisons = valeurs.keys().asSequence().associateWith { cle ->
                            if (cle !in champs || valeurs.optString(cle) != "@{$cle}") return
                            "/$cle"
                        }
                        val lire = { champ: String ->
                            controleur.get(champ.removePrefix("/"))?.getValue() as? String
                        }
                        val contenu = liaisons.mapValues { JsonPrimitive(lire(it.value) ?: return) }
                        val instant = System.currentTimeMillis()
                        val corps =
                            encoderGeste("v0.9", nom, surface, source, instant, JsonObject(contenu))
                        scope.launch(start = CoroutineStart.UNDISPATCHED) {
                            hote.agir(GestePage(corps, liaisons, lire))
                        }
                    }
                }
            }
        }
        val div = remember(contexte, configuration) { DivContext(contexte, configuration) }
        SideEffect {
            couleurs.forEach { (nom, couleur) ->
                val variable = controleur.get("atelier$nom") as Variable.ColorVariable
                variable.set("#%08X".format(couleur.toArgb()))
            }
            champs.forEach { nom ->
                val variable = controleur.get("${nom}Erreur") as Variable.StringVariable
                variable.set(erreurs["/$nom"].orEmpty())
            }
        }
        CompositionLocalProvider(LocalContext provides div) { DivView(carte, modifier) }
    }
}
