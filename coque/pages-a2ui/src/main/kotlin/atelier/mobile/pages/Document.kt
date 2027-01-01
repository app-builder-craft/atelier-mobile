package atelier.mobile.pages

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

internal const val MAX_TEXTE = 2_048
internal const val MAX_COMPOSANTS = 128
internal const val MAX_PROFONDEUR = 16
internal const val MAX_JSON = 24
internal const val MAX_MESSAGES = 3
internal const val CATALOGUE = "https://a2ui.org/specification/v0_9/catalogs/basic/catalog.json"

private val identifiant = Regex("[A-Za-z_][A-Za-z0-9_.-]{0,63}")
private val nomGeste = Regex("[A-Za-z_][A-Za-z0-9_.:-]{0,63}")
private val cheminMenu = Regex("/(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_-]+")

internal fun cheminLocal(chemin: String) =
    chemin.length <= 256 && (chemin == "/" || cheminMenu.matches(chemin))

internal data class Geste(
    val nom: String,
    val liaisons: Map<String, String>,
    val constantes: Map<String, JsonPrimitive> = emptyMap()
)
internal enum class Champ { Texte, Booleen }

internal class Document(
    val version: String,
    val surface: String,
    val messages: List<String>,
    val champs: Map<String, Champ>,
    val champsParComposant: Map<String, String>,
    val donnees: Map<String, JsonPrimitive>,
    val gestes: Map<String, Geste>,
    val destinations: Set<String>,
    val listeEnRacine: Boolean = false
)

internal fun lireDocument(octets: ByteArray): Document {
    val source = octets.decodeToString(throwOnInvalidSequence = true)
    val messages = decouper(source)
    val objets = messages.map { Json.parseToJsonElement(it) as JsonObject }
    val version = objets.first().texte("version")
    require(version == "v0.9" || version == "v0.9.1")

    fun contenu(index: Int, type: String, cles: Set<String>): JsonObject {
        val objet = objets[index]
        require(objet.keys == setOf("version", type) && objet.texte("version") == version)
        return objet.objet(type).also { require(it.keys == cles + "surfaceId") }
    }

    val creation = contenu(0, "createSurface", setOf("catalogId"))
    val surface = creation.id("surfaceId")
    val catalogue = creation.texte("catalogId")
    require(
        catalogue == CATALOGUE || (
            version == "v0.9.1" &&
                catalogue == "https://a2ui.org/specification/v0_9_1/catalogs/basic/catalog.json"
            )
    )

    val misesAJour = 1..objets.lastIndex
    val indexComposants = misesAJour.single { "updateComponents" in objets[it] }
    val indexModele = misesAJour.singleOrNull { it != indexComposants }
    val donnees = linkedMapOf<String, JsonPrimitive>()
    if (indexModele != null) {
        val modele = contenu(indexModele, "updateDataModel", setOf("path", "value"))
        require(modele.texte("surfaceId") == surface && modele.texte("path") == "/")
        aplatir(modele.objet("value"), "", donnees)
    }
    val composants = contenu(indexComposants, "updateComponents", setOf("components"))
    require(composants.texte("surfaceId") == surface)
    val noeuds = composants.getValue("components").tableau().map { it as JsonObject }
    require(noeuds.size in 1..MAX_COMPOSANTS)
    val parId = noeuds.associateBy { it.id("id") }
    require(parId.size == noeuds.size)
    val champs = linkedMapOf<String, Champ>()
    val champsParComposant = linkedMapOf<String, String>()
    val gestes = linkedMapOf<String, Geste>()
    val destinations = linkedSetOf<String>()

    fun texte(valeur: JsonElement) {
        if (valeur is JsonObject) {
            val donnee = donnees.getValue(liaison(valeur))
            require(donnee.isString)
        } else {
            valeur.texte()
        }
    }

    val visites = mutableSetOf<String>()
    fun verifier(id: String, profondeur: Int) {
        // Un seul parent par composant borne aussi le nombre de nœuds réellement rendus.
        require(profondeur <= MAX_PROFONDEUR && visites.add(id))
        val noeud = parId.getValue(id)
        val type = noeud.texte("component")
        val permises = setOf("id", "component", "weight", "accessibility")
        val propres = when (type) {
            "Row", "Column" -> setOf("children", "justify", "align")
            "List" -> setOf("children", "direction", "align")
            "Card" -> setOf("child")
            "Divider" -> setOf("axis")
            "Text" -> setOf("text", "variant")
            "Icon" -> setOf("name")
            "Button" -> setOf("child", "variant", "action")
            "TextField", "CheckBox" -> setOf("label", "value", "variant")
            else -> error("Composant hors profil")
        }
        require(noeud.keys.all { it in permises || it in propres })
        noeud["weight"]?.let {
            val valeur = it as JsonPrimitive
            require(!valeur.isString && valeur.doubleOrNull?.let { it in 0.01..100.0 } == true)
        }
        noeud["accessibility"]?.let {
            val accessibilite = it as JsonObject
            require(accessibilite.keys.all { cle -> cle == "label" || cle == "description" })
            accessibilite.values.forEach(::texte)
        }

        // Les options du catalogue sont des chaînes littérales.
        (propres intersect setOf("justify", "align", "direction", "axis", "variant", "name"))
            .forEach { noeud[it]?.texte() }
        when (type) {
            "Row", "Column", "List" -> {
                if (type == "List") require(profondeur == 1)
                val enfants = noeud.getValue("children").tableau()
                require(enfants.size <= MAX_COMPOSANTS)
                enfants.forEach { verifier(it.texte(), profondeur + 1) }
            }

            "Card" -> verifier(noeud.id("child"), profondeur + 1)

            "Text" -> texte(noeud.getValue("text"))

            "Icon" -> noeud.texte("name")

            "Button" -> {
                val enfant = noeud.id("child")
                require(parId.getValue(enfant).texte("component") in setOf("Text", "Icon"))
                verifier(enfant, profondeur + 1)
                val action = noeud.objet("action")
                when (action.keys.single()) {
                    "event" -> {
                        val evenement = action.objet("event")
                        require(evenement.keys.all { it == "name" || it == "context" })
                        val nom = evenement.texte("name")
                        require(nomGeste.matches(nom))
                        val contexte = evenement["context"] as? JsonObject
                        require("context" !in evenement || contexte != null)
                        val liaisons = linkedMapOf<String, String>()
                        val constantes = linkedMapOf<String, JsonPrimitive>()
                        require(contexte.orEmpty().size <= 16)
                        contexte.orEmpty().forEach { (cle, valeur) ->
                            require(identifiant.matches(cle))
                            if (valeur is JsonObject) {
                                liaisons[cle] = liaison(valeur).also { require(it in donnees) }
                            } else {
                                constantes[cle] = valeur.scalaire()
                            }
                        }
                        gestes[id] = Geste(nom, liaisons, constantes)
                    }

                    "functionCall" -> {
                        val appel = action.objet("functionCall")
                        require(
                            appel.keys == setOf("call", "args") && appel.texte("call") == "openUrl"
                        )
                        val args = appel.objet("args")
                        val destination = args.texte("url")
                        require(args.keys == setOf("url") && cheminLocal(destination))
                        destinations += destination
                    }

                    else -> error("Geste hors profil")
                }
            }

            "TextField", "CheckBox" -> {
                texte(noeud.getValue("label"))
                val champ = liaison(noeud.getValue("value"))
                val definition = if (type == "TextField") Champ.Texte else Champ.Booleen
                val initiale = donnees.getValue(champ)
                if (definition == Champ.Texte) {
                    require(initiale.isString)
                    require(
                        noeud["variant"]?.texte() in setOf(null, "shortText", "longText", "number")
                    )
                } else {
                    require(
                        !initiale.isString && initiale.booleanOrNull != null && "variant" !in noeud
                    )
                }
                require(champs.put(champ, definition) == null)
                champsParComposant[id] = champ
            }
        }
    }

    verifier("root", 1)
    require(visites.size == parId.size)
    return Document(
        version,
        surface,
        // Le rendu part du modèle complet avant de monter les composants.
        listOfNotNull(messages.first(), indexModele?.let(messages::get), messages[indexComposants]),
        champs,
        champsParComposant,
        donnees,
        gestes,
        destinations,
        parId.getValue("root").texte("component") == "List"
    )
}

private fun aplatir(
    objet: JsonObject,
    chemin: String,
    resultat: MutableMap<String, JsonPrimitive>
) {
    require(objet.size <= MAX_COMPOSANTS)
    objet.forEach { (cle, valeur) ->
        require(
            identifiant.matches(cle) && cle !in setOf("path", "call", "__proto__", "constructor")
        )
        val enfant = "$chemin/$cle"
        require(enfant.length <= 256 && enfant.count { it == '/' } <= 8)
        if (valeur is JsonObject) {
            aplatir(valeur, enfant, resultat)
        } else {
            require(resultat.size < MAX_COMPOSANTS)
            resultat[enfant] = valeur.scalaire()
        }
    }
}

private fun JsonElement.scalaire(): JsonPrimitive {
    val valeur = this as JsonPrimitive
    if (valeur.isString) {
        valeur.texte()
    } else {
        require(
            valeur == JsonNull || valeur.booleanOrNull != null ||
                valeur.doubleOrNull?.isFinite() == true
        )
    }
    return valeur
}

private fun liaison(valeur: JsonElement): String {
    val objet = valeur as JsonObject
    require(objet.keys == setOf("path"))
    val chemin = objet.texte("path")
    require(
        chemin.startsWith('/') && chemin.length <= 256 &&
            chemin.substring(1).split('/').all(identifiant::matches)
    )
    return chemin
}

private fun JsonElement.texte(): String {
    val primitif = this as JsonPrimitive
    require(primitif.isString && primitif.content.length <= MAX_TEXTE)
    return primitif.content
}

private fun JsonObject.texte(cle: String) = getValue(cle).texte()
private fun JsonObject.id(cle: String) = texte(cle).also { require(identifiant.matches(it)) }
private fun JsonObject.objet(cle: String) = getValue(cle) as JsonObject
private fun JsonElement.tableau() = this as JsonArray

/**
 * Repère les messages sans réécrire leurs octets. La profondeur est contrôlée avant tout parseur.
 * Les clés répétées sont rejetées avant que deux parseurs puissent les interpréter différemment.
 */
private fun decouper(source: String): List<String> {
    val texte = source.trim { it in " \t\n\r" }
    require(texte.firstOrNull() == '[' && texte.lastOrNull() == ']')
    val piles = mutableListOf<MutableSet<String>?>()
    val messages = mutableListOf<String>()
    var debut = 0
    var position = 0
    while (position < texte.length) {
        when (texte[position]) {
            '{', '[' -> {
                if (piles.size == 1) debut = position
                require(piles.size < MAX_JSON)
                piles += if (texte[position] == '{') mutableSetOf<String>() else null
            }

            '}', ']' -> {
                val objet = piles.removeAt(piles.lastIndex)
                require((objet == null) == (texte[position] == ']'))
                if (piles.size == 1) {
                    require(objet != null && messages.size < MAX_MESSAGES)
                    messages += texte.substring(debut, position + 1)
                }
            }

            '"' -> {
                val ouverture = position++
                while (position < texte.length && texte[position] != '"') {
                    if (texte[position] == '\\') position++
                    position++
                }
                require(position < texte.length)
                var suivant = position + 1
                while (suivant < texte.length && texte[suivant] in " \t\n\r") suivant++
                if (texte.getOrNull(suivant) == ':') {
                    val cle = Json.parseToJsonElement(
                        texte.substring(ouverture, position + 1)
                    ).texte()
                    require(requireNotNull(piles.last()).add(cle))
                }
            }
        }
        position++
    }
    require(piles.isEmpty() && messages.size in 2..MAX_MESSAGES)
    // Vérifie aussi la syntaxe et les séparateurs du tableau d’origine.
    require((Json.parseToJsonElement(texte) as JsonArray).size == messages.size)
    return messages
}
