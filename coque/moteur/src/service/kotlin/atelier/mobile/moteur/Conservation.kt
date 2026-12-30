package atelier.mobile.moteur

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable

/** Pont de stockage utilisé par le raccord de la plateforme. */
interface StockageSession {
    fun lire(): ByteArray?
    fun ecrire(octets: ByteArray)
    fun effacer()
}

internal class Conservation<P, D>(
    private val stockage: StockageSession,
    personne: KSerializer<P>,
    private val adresses: Map<String, String>
) {
    private val serie = Apercu.serializer(personne)

    fun lire(): Connexion<P, D>? = try {
        stockage.lire()?.let {
            val apercu = jsonMoteur.decodeFromString(
                serie,
                it.decodeToString(throwOnInvalidSequence = true)
            )
            require(apercu.adresses == adresses)
            Connexion(
                apercu.jeton,
                SessionActive(apercu.personne, apercu.menu.map { it.menu() }, emptySet(), false)
            )
        }
    } catch (_: Exception) {
        effacer()
        null
    }

    fun enregistrer(connexion: Connexion<P, D>?) {
        if (connexion == null || connexion.etapes.isNotEmpty()) {
            effacer()
        } else {
            try {
                val vue = connexion.vue
                val apercu = Apercu(connexion.jeton, vue.personne, vue.menu.map(::apercu), adresses)
                stockage.ecrire(jsonMoteur.encodeToString(serie, apercu).encodeToByteArray())
            } catch (_: Exception) {
                effacer()
            }
        }
    }

    private fun effacer() {
        try {
            stockage.effacer()
        } catch (_: Exception) {
            // La fermeture de la session en mémoire reste possible.
        }
    }

    @Serializable
    private class Apercu<P>(
        val jeton: String,
        val personne: P,
        val menu: List<Entree>,
        val adresses: Map<String, String>
    )

    @Serializable
    private class Entree(val titre: String, val chemin: String, val enfants: List<Entree>) {
        fun menu(): Menu = Menu(titre, chemin, emptyList(), enfants.map { it.menu() })
    }

    private fun apercu(menu: Menu): Entree =
        Entree(menu.titre, menu.chemin, menu.enfants.map(::apercu))
}
