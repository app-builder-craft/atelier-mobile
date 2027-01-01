package atelier.mobile.moteur

import io.ktor.client.request.forms.InputProvider
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.ParametersBuilder
import io.ktor.http.content.TextContent
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.CancellationException
import kotlinx.io.asSource
import kotlinx.io.buffered
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class Reponse<P, D>(
    val statut: Int,
    private val media: String?,
    private val corps: ByteArray,
    private val disposition: String?,
    private val secrets: List<String>,
    val jetonEnvoye: String?
) {
    var ouverture: Connexion<P, D>? = null
        private set
    var defi: Defi? = null
        private set
    var terminee = false
        private set
    var delai: Long? = null
        private set

    fun <T> selonFormat(vararg lectures: () -> T): T {
        for (lire in lectures) {
            try {
                return lire()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Le statut ne désigne aucun format déclaré.
            }
        }
        error("Aucun format de succès lisible")
    }

    fun json(type: String, pointeur: String = ""): JsonElement {
        require(media == type)
        return requireNotNull(jsonBrut().pointeur(pointeur))
    }

    fun <T> json(type: String, serie: KSerializer<T>, pointeur: String = ""): T =
        jsonMoteur.decodeFromJsonElement(serie, json(type, pointeur))

    private fun jsonBrut() =
        jsonMoteur.parseToJsonElement(corps.decodeToString(throwOnInvalidSequence = true))

    fun formatPage(): String = requireNotNull(media)

    fun page(type: String = MEDIA_PAGE): ByteArray {
        require(statut == 200 && media == type)
        return corps
    }

    fun fichier(type: String): Fichier {
        require(media == type)
        val nom = disposition?.let {
            runCatching { ContentDisposition.parse(it) }.getOrNull()
        }?.let {
            it.parameter("filename*")?.let(::nomEtendu) ?: it.parameter("filename")
        }?.substringAfterLast('/')?.substringAfterLast('\\')?.takeIf {
            it.isNotBlank() && it !in setOf(".", "..") && it.none(Char::isISOControl)
        }?.let(::cacher)
        return Fichier(nom, corps, type)
    }

    private fun nomEtendu(valeur: String): String? {
        if (!valeur.substringBefore("'").equals("UTF-8", ignoreCase = true) ||
            valeur.count { it == '\'' } < 2
        ) {
            return null
        }
        return runCatching {
            java.net.URLDecoder.decode(
                valeur.substringAfter("'").substringAfter("'").replace("+", "%2B"),
                Charsets.UTF_8
            )
        }.getOrNull()
    }

    private fun cacher(texte: String) = secrets.fold(texte) { valeur, secret ->
        valeur.replace(secret, "[masqué]")
    }

    fun <M> refus(sansMotif: M, motiver: (Int, String) -> M): ResultatAppel.Refus<M> {
        val probleme = runCatching { jsonBrut() as? JsonObject }.getOrNull()
        val motif = probleme?.get("type").chaine()?.takeIf { it.isNotBlank() }?.let {
            motiver(statut, cacher(it))
        } ?: sansMotif
        val message = sequenceOf("detail", "message", "title").mapNotNull {
            probleme?.get(it).chaine()
        }
            .firstOrNull { it.isNotBlank() }?.let(::cacher)
        fun champ(cle: String?, valeur: JsonElement?) =
            valeur.chaine()?.takeIf { it.isNotBlank() }?.let {
                if (cle.isNullOrBlank()) null else ErreurChamp(cacher(cle), cacher(it))
            }
        val champs = when (val erreurs = probleme?.get("errors")) {
            is JsonArray -> erreurs.mapNotNull {
                val erreur = it as? JsonObject
                champ(
                    erreur?.get("field").chaine() ?: erreur?.get("pointer").chaine(),
                    erreur?.get("message") ?: erreur?.get("detail")
                )
            }

            is JsonObject -> erreurs.flatMap { (cle, valeur) ->
                if (valeur is JsonArray) {
                    valeur.mapNotNull {
                        champ(cle, it)
                    }
                } else {
                    listOfNotNull(champ(cle, valeur))
                }
            }

            else -> emptyList()
        }
        return ResultatAppel.Refus(statut, motif, champs, message)
    }

    fun ouvrir(connexion: Connexion<P, D>) {
        ouverture = connexion
    }
    fun attendre(reference: String, duree: Long?) {
        require(reference.isNotBlank())
        defi = Defi(reference, EtapeConnexion.CodeRecu(duree))
    }
    fun terminer() {
        terminee = true
    }
    fun lireDelai(pointeur: String) {
        delai = runCatching { jsonBrut().pointeur(pointeur).duree() }.getOrNull()
    }
}

internal fun JsonElement?.chaine() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun segment(argument: Any): String {
    val valeur = argument.toString()
    require(valeur.isNotBlank() && valeur !in setOf(".", "..") && valeur.none(Char::isISOControl))
    return buildString {
        for (octet in valeur.encodeToByteArray(throwOnInvalidSequence = true)) {
            val code = octet.toInt() and 255
            val c = code.toChar()
            if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._~") {
                append(c)
            } else {
                append('%')
                append("0123456789ABCDEF"[code shr 4])
                append("0123456789ABCDEF"[code and 15])
            }
        }
    }
}

private fun composant(valeur: String) = valeur.encodeURLParameter(spaceToPlus = false)

internal fun ParametersBuilder.parametre(cle: String, valeur: Any?) {
    if (valeur != null) append(composant(cle), composant(valeur.toString()))
}

internal fun ParametersBuilder.liste(cle: String, valeurs: List<Any>?, separateur: String?) {
    if (valeurs == null) return
    val encodees = valeurs.map { composant(it.toString()) }
    val nom = composant(cle)
    if (separateur ==
        null
    ) {
        appendAll(nom, encodees)
    } else {
        append(nom, encodees.joinToString(separateur))
    }
}

internal fun <T> corpsJson(serie: KSerializer<T>, valeur: T) =
    TextContent(jsonMoteur.encodeToString(serie, valeur), ContentType.Application.Json)

internal fun <T> partie(serie: KSerializer<T>, valeur: T) =
    jsonMoteur.encodeToJsonElement(serie, valeur)

internal fun <T : Any> partieChamp(serie: KSerializer<T>, champ: Champ<T>) =
    (champ as? Champ.Present)?.let { partie(serie.nullable, it.valeur) }

internal fun corpsJson(valeur: JsonElement) =
    TextContent(valeur.toString(), ContentType.Application.Json)

internal fun formulaire(vararg champs: Pair<String, Any?>) = MultiPartFormDataContent(
    formData {
        fun ajouter(cle: String, valeur: Any) {
            require(cle.none { it.isISOControl() || it == '"' || it == '\\' })
            when (valeur) {
                Champ.Absent -> Unit

                is Champ.Present<*> -> ajouter(cle, valeur.valeur ?: JsonNull)

                is Iterable<*> -> valeur.filterNotNull().forEach { ajouter(cle, it) }

                is PieceJointe -> {
                    val nom = valeur.nom?.takeIf { it.isNotBlank() } ?: "fichier"
                    require(nom.none { it.isISOControl() || it in "\"\\/" })
                    val entetes = Headers.build {
                        append(HttpHeaders.ContentDisposition, "filename=\"$nom\"")
                        append(HttpHeaders.ContentType, ContentType.parse(valeur.type).toString())
                    }
                    when (valeur) {
                        is Fichier -> append(cle, valeur.octets, entetes)

                        is PieceJointe.Flux -> append(
                            cle,
                            InputProvider { valeur.ouvrir().asSource().buffered() },
                            entetes
                        )
                    }
                }

                is JsonPrimitive -> append(cle, if (valeur == JsonNull) "null" else valeur.content)

                else -> append(cle, valeur.toString())
            }
        }
        champs.forEach { (cle, valeur) -> if (valeur != null) ajouter(cle, valeur) }
    }
)

internal fun corpsDefi(
    cle: String,
    reference: String,
    code: Pair<String, String>? = null,
    longueur: Int = 0,
    numerique: Boolean = false
) = corpsJson(
    buildJsonObject {
        put(cle, reference)
        code?.let { (nom, saisie) ->
            val compacte = saisie.filterNot(Char::isWhitespace)
            require(compacte.length == longueur && (!numerique || compacte.all { it in '0'..'9' }))
            put(nom, compacte)
        }
    }
)
