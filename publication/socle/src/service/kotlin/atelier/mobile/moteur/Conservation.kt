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
    private val adresses: Map<String, String>,
    droits: Iterable<D>,
    private val code: (D) -> String
) {
    private val droitsParCode = droits.associateBy(code)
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
                SessionActive(
                    apercu.personne,
                    apercu.menu.map { it.menu() },
                    apercu.droits.mapNotNull(droitsParCode::get).toSet()
                ),
                langue = apercu.langue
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
                val apercu = Apercu(
                    connexion.jeton,
                    vue.personne,
                    vue.menu.map(::apercu),
                    adresses,
                    vue.droits.map(code),
                    connexion.langue
                )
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
        val adresses: Map<String, String>,
        val droits: List<String> = emptyList(),
        val langue: String? = "fr"
    )

    @Serializable
    private class Entree(
        val titre: String,
        val chemin: String,
        val enfants: List<Entree>,
        val actions: List<String> = emptyList(),
        val ancetreAdmis: Boolean = true
    ) {
        fun menu(): Menu = Menu(titre, chemin, actions, enfants.map { it.menu() }).also {
            it.ancetreAdmis = ancetreAdmis
        }
    }

    private fun apercu(menu: Menu): Entree =
        Entree(menu.titre, menu.chemin, menu.enfants.map(::apercu), menu.actions, menu.ancetreAdmis)
}
