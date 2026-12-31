package atelier.mobile.pages

import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.OffsetTime
import java.time.ZoneOffset
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

private val profil = requireNotNull(Document::class.java.getResourceAsStream("/profil-a2ui.json"))
    .bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
private val composantsProfil = profil.getValue("composants").jsonObject
private val limites = profil.getValue("limites").jsonObject
internal fun limite(nom: String) = limites.getValue(nom).jsonPrimitive.int
internal val MAX_TEXTE = limite("texte")
internal val MAX_COMPOSANTS = limite("noeuds")
internal val MAX_PROFONDEUR = limite("profondeur")
internal val MAX_JSON = limite("json")
internal val MAX_MESSAGES = limite("messages")
internal val CATALOGUE = profil.getValue("catalogue").texte()

private val identifiant = Regex("[A-Za-z_][A-Za-z0-9_.-]{0,63}")
private val segment = Regex("(?:[A-Za-z_][A-Za-z0-9_.-]{0,63}|0|[1-9][0-9]{0,2})")
private val nomGeste = Regex("[A-Za-z_][A-Za-z0-9_.:-]{0,63}")
private val cheminMenu = Regex("/(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_-]+")
private val urlImage = Regex(profil.getValue("image").texte())
private val texteAvecLien = Regex("[<>\\[\\]]|(?:https?|mailto):", RegexOption.IGNORE_CASE)
private val clesReservees = setOf("path", "call", "__proto__", "constructor")
private val controles = profil.getValue("controles").jsonArray.map { it.texte() }.toSet()

internal fun cheminLocal(chemin: String) =
    chemin.length <= limite("chemin") && (chemin == "/" || cheminMenu.matches(chemin))

internal fun cheminImage(chemin: String) = urlImage.matches(chemin)

internal data class Geste(
    val nom: String,
    val liaisons: Map<String, String>,
    val constantes: Map<String, JsonPrimitive> = emptyMap(),
    val source: String? = null
)

internal enum class Champ { Texte, Booleen, Nombre, Choix }

internal class Document(
    val version: String,
    val surface: String,
    val messages: List<String>,
    val champs: Map<String, Champ>,
    val champsParComposant: Map<String, String>,
    val donnees: Map<String, JsonElement>,
    val gestes: Map<String, Geste>,
    val destinations: Set<String>,
    val listeEnRacine: Boolean = false,
    val valeursChoix: Map<String, Set<String>> = emptyMap(),
    val bornesNombre: Map<String, ClosedFloatingPointRange<Double>> = emptyMap()
) {
    fun saisieValide(chemin: String, valeur: Any?) = when (champs[chemin]) {
        Champ.Texte -> valeur is String && valeur.length <= MAX_TEXTE

        Champ.Booleen -> valeur is Boolean

        Champ.Nombre -> valeur is Number && valeur.toDouble() in bornesNombre.getValue(chemin)

        Champ.Choix -> valeur is List<*> && valeur.size <= limite("choix") &&
            valeur.distinct().size == valeur.size &&
            valeur.all { it in valeursChoix.getValue(chemin) }

        null -> false
    }
}

internal fun lireDocument(octets: ByteArray): Document {
    require(octets.size <= limite("octets"))
    val messages = decouper(octets.decodeToString(throwOnInvalidSequence = true))
    val objets = messages.map { Json.parseToJsonElement(it).jsonObject }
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
    val donnees = linkedMapOf<String, JsonElement>()
    if (indexModele != null) {
        val modele = contenu(indexModele, "updateDataModel", setOf("path", "value"))
        require(modele.texte("surfaceId") == surface && modele.texte("path") == "/")
        val racine = modele.objet("value")
        require(racine.size <= limite("donnees"))
        racine.forEach { (cle, valeur) -> indexer(valeur, "/${cleDonnee(cle)}", donnees) }
    }
    val miseAJour = contenu(indexComposants, "updateComponents", setOf("components"))
    require(miseAJour.texte("surfaceId") == surface)
    val noeuds = miseAJour.getValue("components").jsonArray.map { it.jsonObject }
    require(noeuds.size in 1..MAX_COMPOSANTS)
    val parId = noeuds.associateBy { it.id("id") }
    require(parId.size == noeuds.size)

    val rendu = CatalogueDocument(parId, donnees)
    rendu.visiter("root", 1)
    require(rendu.visites.size == parId.size)
    val dessin = buildJsonObject {
        put("version", version)
        putJsonObject("updateComponents") {
            put("surfaceId", surface)
            put("components", JsonArray(rendu.noeuds))
        }
    }
    return Document(
        version, surface,
        listOfNotNull(
            messages.first(),
            indexModele?.let(messages::get),
            if (rendu.gabarit) dessin.toString() else messages[indexComposants]
        ),
        rendu.champs, rendu.champsParComposant, donnees, rendu.gestes, rendu.destinations,
        parId.getValue("root").texte("component") == "List", rendu.choix, rendu.nombres
    )
}

private class CatalogueDocument(
    private val parId: Map<String, JsonObject>,
    private val donnees: Map<String, JsonElement>
) {
    val visites = mutableSetOf<String>()
    val noeuds = mutableListOf<JsonObject>()
    val champs = linkedMapOf<String, Champ>()
    val champsParComposant = linkedMapOf<String, String>()
    val gestes = linkedMapOf<String, Geste>()
    val destinations = linkedSetOf<String>()
    val choix = linkedMapOf<String, Set<String>>()
    val nombres = linkedMapOf<String, ClosedFloatingPointRange<Double>>()
    var gabarit = false
        private set
    private val visitesParInstance = mutableSetOf<String>()
    private val parents = mutableMapOf<String, String>()
    private val ressources = mutableSetOf<String>()
    private var images = 0
    private var vues = 0

    fun visiter(
        id: String,
        profondeur: Int,
        portee: String = "",
        suffixe: String = "",
        actif: Boolean = true,
        parent: String = "",
        declencheur: Boolean = false
    ): String {
        val instance = id + suffixe
        require(profondeur <= MAX_PROFONDEUR && visitesParInstance.add(instance))
        if (actif) require(++vues <= MAX_COMPOSANTS)
        require(parents.getOrPut(id) { parent } == parent)
        visites += id
        val origine = parId.getValue(id)
        val type = origine.texte("component")
        val fiche = composantsProfil.objet(type)
        val propres = fiche.getValue("proprietes").jsonArray.map { it.texte() }
        val requises = fiche.getValue("requises").jsonArray.map { it.texte() }
        require(
            origine.keys.all {
                it in propres ||
                    it in setOf("id", "component", "weight", "accessibility")
            } &&
                origine.keys.containsAll(requises)
        )
        for ((cle, valeurs) in fiche.objet("options")) {
            origine[cle]?.let { option ->
                val valeur = if (type == "Icon") resoudre(option, portee, actif) else option
                if (valeur != null) require(valeur in valeurs.jsonArray)
            }
        }
        origine["weight"]?.let { require(it.nombre() in 0.01..100.0) }
        require(!declencheur || type == "Button")
        val resultat = origine.toMutableMap()
        resultat["id"] = JsonPrimitive(instance)
        fun liaisonAbsolue(v: JsonElement): JsonElement = if (v is JsonObject) {
            JsonObject(mapOf("path" to JsonPrimitive(cheminLie(v, portee))))
        } else {
            v
        }
        fun chaine(cle: String, nonVide: Boolean = false) {
            origine[cle]?.let { v ->
                texteVisible(v, portee, actif, nonVide)
                resultat[cle] = liaisonAbsolue(v)
            }
        }
        origine["accessibility"]?.jsonObject?.let { attributs ->
            require(attributs.keys.all { it == "label" || it == "description" })
            for (valeur in attributs.values) texteVisible(valeur, portee, actif)
            resultat["accessibility"] = JsonObject(attributs.mapValues { liaisonAbsolue(it.value) })
        }
        fun enfant(cle: String, ouvreModal: Boolean = false) {
            resultat[cle] = JsonPrimitive(
                visiter(
                    origine.id(cle),
                    profondeur + 1,
                    portee,
                    suffixe,
                    actif,
                    id,
                    ouvreModal
                )
            )
        }
        when (type) {
            "Row", "Column", "List" -> {
                require(type != "List" || profondeur == 1)
                val enfants = origine.getValue("children")
                resultat["children"] = if (enfants is JsonArray) {
                    JsonArray(
                        enfants.map {
                            JsonPrimitive(
                                visiter(it.texte(), profondeur + 1, portee, suffixe, actif, id)
                            )
                        }
                    )
                } else {
                    gabarit = true
                    val modele = enfants.jsonObject
                    require(modele.keys == setOf("componentId", "path"))
                    val cible = modele.id("componentId")
                    val chemin = cheminAbsolu(modele.texte("path"), portee)
                    val elements = if (actif) {
                        donnees.getValue(
                            chemin
                        ).jsonArray
                    } else {
                        JsonArray(emptyList())
                    }
                    require(
                        elements.size <= limite("elements") && elements.all {
                            it is JsonObject
                        }
                    )
                    if (elements.isEmpty()) {
                        visiter(cible, profondeur + 1, "$chemin/0", "$suffixe:0", false, id)
                    }
                    JsonArray(
                        elements.indices.map { index ->
                            JsonPrimitive(
                                visiter(
                                    cible,
                                    profondeur + 1,
                                    "$chemin/$index",
                                    "$suffixe:$index",
                                    actif,
                                    id
                                )
                            )
                        }
                    )
                }
            }

            "Card" -> enfant("child")

            "Modal" -> {
                enfant("trigger", true)
                enfant("content")
            }

            "Tabs" -> {
                val onglets = origine.getValue("tabs").jsonArray
                require(onglets.size in 1..limite("onglets"))
                resultat["tabs"] = JsonArray(
                    onglets.map {
                        val onglet = it.jsonObject
                        require(onglet.keys == setOf("title", "child"))
                        val titre = onglet.getValue("title")
                        texteVisible(titre, portee, actif, true)
                        val enfant =
                            visiter(onglet.id("child"), profondeur + 1, portee, suffixe, actif, id)
                        JsonObject(
                            mapOf(
                                "title" to liaisonAbsolue(titre),
                                "child" to JsonPrimitive(enfant)
                            )
                        )
                    }
                )
            }

            "Text" -> chaine("text")

            "Icon" -> resultat["name"] = liaisonAbsolue(origine.getValue("name"))

            "Image" -> {
                val url = origine.texte("url")
                require(cheminImage(url))
                ressources += url
                require(ressources.size <= limite("images"))
                chaine("description", true)
                if (actif) require(++images <= limite("images"))
            }

            "Button" -> {
                require(
                    parId.getValue(origine.id("child")).texte("component") in setOf("Text", "Icon")
                )
                enfant("child")
                val action = origine.objet("action")
                resultat["action"] = when (action.keys.single()) {
                    "event" -> {
                        val evenement = action.objet("event")
                        require(evenement.keys.all { it == "name" || it == "context" })
                        val nom = evenement.texte("name")
                        require(nomGeste.matches(nom))
                        val contexte = evenement["context"]?.jsonObject.orEmpty()
                        require(contexte.size <= limite("contexte"))
                        val liaisons = linkedMapOf<String, String>()
                        val constantes = linkedMapOf<String, JsonPrimitive>()
                        for ((cle, valeur) in contexte) {
                            cleDonnee(cle)
                            if (valeur is JsonObject) {
                                liaisons[cle] = cheminLie(valeur, portee)
                                resoudre(valeur, portee, actif)?.let {
                                    require(it is JsonPrimitive || it.isChoix())
                                }
                            } else {
                                constantes[cle] = valeur.scalaire()
                            }
                        }
                        if (declencheur) require(nom == "ouvrir" && contexte.isEmpty())
                        if (actif && !declencheur) {
                            gestes[instance] =
                                Geste(nom, liaisons, constantes, id.takeIf { it != instance })
                        }
                        JsonObject(
                            mapOf(
                                "event" to JsonObject(
                                    evenement + (
                                        "context" to JsonObject(
                                            contexte.mapValues {
                                                liaisonAbsolue(it.value)
                                            }
                                        )
                                        )
                                )
                            )
                        )
                    }

                    "functionCall" -> {
                        require(!declencheur)
                        val appel = action.objet("functionCall")
                        require(
                            appel.keys.all { it in setOf("call", "args", "returnType") } &&
                                appel.texte("call") == "openUrl" &&
                                appel["returnType"]?.texte() in setOf(null, "void")
                        )
                        val args = appel.objet("args")
                        val destination = args.texte("url")
                        require(args.keys == setOf("url") && cheminLocal(destination))
                        if (actif) destinations += destination
                        action
                    }

                    else -> error("Geste hors profil")
                }
            }

            "TextField", "CheckBox", "ChoicePicker", "Slider", "DateTimeInput" -> {
                chaine("label")
                val definition = when (type) {
                    "CheckBox" -> Champ.Booleen
                    "Slider" -> Champ.Nombre
                    "ChoicePicker" -> Champ.Choix
                    else -> Champ.Texte
                }
                val valeur = origine.getValue("value")
                val champ = cheminLie(valeur, portee)
                val initiale = resoudre(valeur, portee, actif)
                // Les gabarits répètent des vues et des gestes. Les champs modifiables ont un chemin stable.
                require(suffixe.isEmpty() && champ.split('/').drop(1).all(identifiant::matches))
                resultat["value"] = liaisonAbsolue(valeur)
                when (type) {
                    "TextField" -> require(initiale?.jsonPrimitive?.isString == true)

                    "CheckBox" -> require(initiale?.booleen() != null)

                    "ChoicePicker" -> {
                        val options = origine.getValue("options").jsonArray
                        require(options.size in 1..limite("choix"))
                        val valeurs = linkedSetOf<String>()
                        resultat["options"] = JsonArray(
                            options.map {
                                val option = it.jsonObject
                                require(
                                    option.keys == setOf("value", "label") &&
                                        valeurs.add(option.texte("value"))
                                )
                                val label = option.getValue("label")
                                texteVisible(label, portee, actif, true)
                                JsonObject(option + ("label" to liaisonAbsolue(label)))
                            }
                        )
                        require(
                            initiale != null && initiale.isChoix() &&
                                initiale.jsonArray.all { it.texte() in valeurs } &&
                                (
                                    origine["variant"]?.texte() == "multipleSelection" ||
                                        initiale.jsonArray.size <= 1
                                    )
                        )
                        origine["filterable"]?.booleen()
                        choix[champ] = valeurs
                    }

                    "Slider" -> {
                        val min = origine["min"]?.nombre() ?: 0.0
                        val max = origine.getValue("max").nombre()
                        require(min < max && requireNotNull(initiale).nombre() in min..max)
                        nombres[champ] = min..max
                    }

                    "DateTimeInput" -> {
                        val date = origine["enableDate"]?.booleen() ?: false
                        val heure = origine["enableTime"]?.booleen() ?: false
                        require(date || heure)
                        val temps = requireNotNull(initiale).texte()
                        if (temps.isNotEmpty()) dateIso(temps)
                        val min = origine["min"]?.texte()?.let(::dateIso)
                        val max = origine["max"]?.texte()?.let(::dateIso)
                        require(min == null || max == null || min <= max)
                    }
                }
                require(champs.put(champ, definition) == null)
                champsParComposant[instance] = champ
            }
        }
        origine["checks"]?.let {
            resultat["checks"] = verifierControles(it.jsonArray, portee, actif)
        }
        if (actif) noeuds += JsonObject(resultat)
        return instance
    }

    private fun verifierControles(regles: JsonArray, portee: String, actif: Boolean): JsonArray {
        require(regles.size <= limite("controles"))
        return JsonArray(
            regles.map {
                val regle = it.jsonObject
                require(regle.keys == setOf("condition", "message"))
                texteVisible(regle.getValue("message"), "", true, true)
                val condition = regle.getValue("condition")
                if (condition is JsonObject && "call" in condition) {
                    val nom = condition.texte("call")
                    require(
                        nom in controles &&
                            condition.keys.all { it in setOf("call", "args", "returnType") } &&
                            condition["returnType"]?.texte() in setOf(null, "boolean")
                    )
                    val args = condition.objet("args")
                    val valeur = args.getValue("value")
                    val resolue = resoudre(valeur, portee, actif)
                    if (nom in setOf("length", "numeric")) {
                        require(
                            args.keys.all {
                                it in setOf("value", "min", "max")
                            } && args.size >= 2
                        )
                        val min = args["min"]?.nombre()
                        val max = args["max"]?.nombre()
                        require(min == null || max == null || min <= max)
                        if (nom == "length") {
                            require(
                                listOfNotNull(min, max).all { n ->
                                    n in 0.0..MAX_TEXTE.toDouble() &&
                                        n % 1 == 0.0
                                }
                            )
                        }
                    } else {
                        require(args.keys == setOf("value"))
                    }
                    when (nom) {
                        "email", "length" -> resolue?.texte()

                        "numeric" -> resolue?.nombre()

                        else -> require(
                            resolue == null || resolue is JsonPrimitive || resolue.isChoix()
                        )
                    }
                    val ajustes = if (valeur is JsonObject) {
                        args + (
                            "value" to JsonObject(
                                mapOf("path" to JsonPrimitive(cheminLie(valeur, portee)))
                            )
                            )
                    } else {
                        args
                    }
                    JsonObject(
                        regle +
                            ("condition" to JsonObject(condition + ("args" to JsonObject(ajustes))))
                    )
                } else {
                    resoudre(condition, portee, actif)?.booleen()
                    if (condition is JsonObject) {
                        JsonObject(
                            regle + (
                                "condition" to JsonObject(
                                    mapOf("path" to JsonPrimitive(cheminLie(condition, portee)))
                                )
                                )
                        )
                    } else {
                        regle
                    }
                }
            }
        )
    }

    private fun resoudre(v: JsonElement, portee: String, actif: Boolean): JsonElement? =
        if (v is JsonObject) {
            cheminLie(v, portee).let {
                if (actif) donnees.getValue(it) else null
            }
        } else {
            v
        }

    private fun texteVisible(
        v: JsonElement,
        portee: String,
        actif: Boolean,
        nonVide: Boolean = false
    ) {
        resoudre(v, portee, actif)?.texte()?.let {
            require(!texteAvecLien.containsMatchIn(it) && (!nonVide || it.isNotBlank()))
        }
    }
}

private fun dateIso(texte: String): Long {
    require(texte.length <= 35)
    return when {
        'T' in texte -> OffsetDateTime.parse(texte).toInstant().toEpochMilli()

        ':' in texte -> {
            val heure = if (texte.endsWith('Z') || '+' in texte || '-' in texte) {
                OffsetTime.parse(texte)
            } else {
                LocalTime.parse(texte).atOffset(ZoneOffset.UTC)
            }
            heure.atDate(LocalDate.ofEpochDay(0)).toInstant().toEpochMilli()
        }

        else -> LocalDate.parse(texte).toEpochDay() * 86_400_000L
    }
}

private fun cleDonnee(cle: String) = cle.also {
    require(identifiant.matches(it) && it !in clesReservees)
}
private fun indexer(v: JsonElement, chemin: String, index: MutableMap<String, JsonElement>) {
    require(
        index.size < limite("donnees") && chemin.length <= limite("chemin") &&
            chemin.count { it == '/' } <= limite("segments")
    )
    index[chemin] = v
    when (v) {
        is JsonObject -> v.forEach { (cle, valeur) ->
            indexer(valeur, "$chemin/${cleDonnee(cle)}", index)
        }

        is JsonArray -> {
            require(v.size <= limite("elements"))
            v.forEachIndexed { i, valeur -> indexer(valeur, "$chemin/$i", index) }
        }

        is JsonPrimitive -> v.scalaire()
    }
}

private fun cheminAbsolu(chemin: String, portee: String): String {
    require(chemin.startsWith('/') || portee.isNotEmpty())
    val absolu = if (chemin.startsWith('/')) chemin else "$portee/$chemin"
    val segments = absolu.drop(1).split('/')
    require(
        absolu.length <= limite("chemin") && segments.size <= limite("segments") &&
            segments.all { segment.matches(it) && it !in clesReservees }
    )
    return absolu
}

private fun cheminLie(v: JsonElement, portee: String): String {
    val objet = v.jsonObject
    require(objet.keys == setOf("path"))
    return cheminAbsolu(objet.texte("path"), portee)
}

private fun JsonElement.isChoix(): Boolean =
    this is JsonArray && all { it is JsonPrimitive && it.isString } &&
        distinct().size == size
private fun JsonElement.scalaire(): JsonPrimitive = jsonPrimitive.also {
    if (it.isString) {
        it.texte()
    } else {
        require(it == JsonNull || it.booleanOrNull != null || it.doubleOrNull?.isFinite() == true)
    }
}
private fun JsonElement.nombre(): Double = jsonPrimitive.let {
    require(!it.isString)
    requireNotNull(it.doubleOrNull).also { n ->
        require(n.isFinite() && n in -limite("nombre").toDouble()..limite("nombre").toDouble())
    }
}
private fun JsonElement.booleen(): Boolean = jsonPrimitive.let {
    require(!it.isString)
    requireNotNull(it.booleanOrNull)
}
private fun JsonElement.texte(): String = jsonPrimitive.let {
    require(it.isString && it.content.length <= MAX_TEXTE)
    it.content
}
private fun JsonObject.texte(cle: String) = getValue(cle).texte()
private fun JsonObject.id(cle: String) = texte(cle).also { require(identifiant.matches(it)) }
private fun JsonObject.objet(cle: String) = getValue(cle).jsonObject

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
