package atelier.mobile.moteur

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal val jsonMoteur = Json { ignoreUnknownKeys = true }

internal class SerieChamp<T : Any>(private val contenu: KSerializer<T>) : KSerializer<Champ<T>> {
    private val valeur = contenu.nullable
    override val descriptor get() = valeur.descriptor

    override fun deserialize(decoder: Decoder): Champ<T> =
        Champ.Present(decoder.decodeSerializableValue(valeur))

    override fun serialize(encoder: Encoder, value: Champ<T>) {
        require(value is Champ.Present)
        encoder.encodeSerializableValue(valeur, value.valeur)
    }
}

// La valeur par défaut autorise l’omission. Le décodeur du type reste non nullable.
internal open class Optionnelle<T : Any>(serie: () -> KSerializer<T>) : KSerializer<T?> {
    private val contenu by lazy(serie)
    override val descriptor get() = contenu.nullable.descriptor

    override fun deserialize(decoder: Decoder): T = decoder.decodeSerializableValue(contenu)

    override fun serialize(encoder: Encoder, value: T?) =
        encoder.encodeSerializableValue(contenu, requireNotNull(value))
}

// Le lecteur JSON de kotlinx accepte aussi des nombres et booléens entre guillemets.
internal open class ScalaireJson<T>(private val natif: KSerializer<T>) : KSerializer<T> by natif {
    override fun deserialize(decoder: Decoder): T {
        val entree = decoder as JsonDecoder
        val brut = entree.decodeJsonElement()
        require(brut is JsonPrimitive && brut != JsonNull && !brut.isString)
        return entree.json.decodeFromJsonElement(natif, brut)
    }
}

internal object IntJson : ScalaireJson<Int>(Int.serializer())
internal object DoubleJson : ScalaireJson<Double>(Double.serializer())
internal object BooleanJson : ScalaireJson<Boolean>(Boolean.serializer())

internal object SerieValeurJson : KSerializer<ValeurJson> {
    override val descriptor get() = JsonElement.serializer().descriptor

    override fun deserialize(decoder: Decoder): ValeurJson =
        ValeurJson((decoder as JsonDecoder).decodeJsonElement().also { require(it != JsonNull) })

    override fun serialize(encoder: Encoder, value: ValeurJson) =
        (encoder as JsonEncoder).encodeJsonElement(value.brut.also { require(it != JsonNull) })
}

internal class Branche<U>(
    val cle: String,
    val lire: (Json, JsonObject) -> U,
    val ecrire: (Json, U) -> JsonElement?
)

internal fun <U, B : Any> branche(
    cle: String,
    serie: KSerializer<B>,
    envelopper: (B) -> U,
    extraire: (U) -> B?
) = Branche(
    cle,
    { json, objet -> envelopper(json.decodeFromJsonElement(serie, objet)) },
    { json, valeur -> extraire(valeur)?.let { json.encodeToJsonElement(serie, it) } }
)

internal open class Union<U>(
    nom: String,
    private val fermee: Boolean,
    private vararg val branches: Branche<U>
) : KSerializer<U> {
    override val descriptor = buildClassSerialDescriptor(nom)

    override fun deserialize(decoder: Decoder): U {
        val entree = decoder as JsonDecoder
        val objet = entree.decodeJsonElement() as? JsonObject
            ?: throw SerializationException("Objet d’union attendu")
        val branche = branches.singleOrNull { it.cle in objet }
            ?: throw SerializationException("Une seule branche d’union attendue")
        require(!fermee || objet.size == 1)
        return branche.lire(entree.json, objet)
    }

    override fun serialize(encoder: Encoder, value: U) {
        val sortie = encoder as JsonEncoder
        val objet = branches.firstNotNullOfOrNull { it.ecrire(sortie.json, value) }
            ?: throw SerializationException("Branche d’union inconnue")
        sortie.encodeJsonElement(objet)
    }
}
