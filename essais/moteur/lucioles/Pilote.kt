package atelier.mobile.moteur

import kotlinx.serialization.json.*

private fun objet(vararg champs: Pair<String, String>) = buildJsonObject { champs.forEach { (cle, valeur) -> put(cle, valeur) } }

internal object donnees {
    val nombre = 42
    val chemin = "studio"
    val action = "reserver"
    val curseur = ""
    val creneau = """[{"creneau":"c1","debut":"2030-01-03T12:00:00Z","etat":"réservé par moi"}]"""
    private val reserve = """{"creneau":"c1","etat":"réservé par moi"}"""
    private val motifs = mapOf(
        Motif.IDENTIFICATION to "identification", Motif.INTERDIT to "interdit",
        Motif.INTROUVABLE to "introuvable", Motif.OCCUPE to "occupe", Motif.COMMENCE to "commence",
        Motif.INVALIDE to "invalide", Motif.TROP_DE_TENTATIVES to "trop-de-tentatives", Motif.ERREUR_INTERNE to "erreur-interne",
    )
    val succes get() = mapOf(
        "entrer" to connexion,
        "lister" to creneau, "reserver" to reserve, "sortir" to "",
    )

    fun requete(id: String, note: JsonElement?) = when (id) {
        "entrer" -> lire(entree)
        "reserver" -> lire("""{"creneau":"c1"}""")
        else -> null
    }

    fun code(motif: Motif) = "urn:studio:${motifs.getValue(motif)}"
    fun refus(id: String, statut: Int) = "urn:studio:" + (mapOf(
        401 to "identification", 403 to "interdit", 404 to "introuvable", 409 to "occupe",
        429 to "trop-de-tentatives", 500 to "erreur-interne",
    )[statut] ?: "invalide")

    fun cas() = listOf(
        Cas("reserver", "reserver/autre-409", """{"type":"urn:studio:commence","title":"Refus","status":409}""",
            statut = 409, attendu = motif(409, "urn:studio:commence")),
        Cas("lister", "lister/vide", "[]"),
    )

    suspend fun appeler(service: Service, cas: Cas): JsonElement = when (cas.id) {
        "entrer" -> resultat(service.entrer(Entree("luc", "test"))) {
            val vue = checkNotNull(service.session.value)
            buildJsonObject {
                put("personne", objet("identifiant" to vue.personne.identifiant))
                put("menu", JsonArray(vue.menu.map { item ->
                    buildJsonObject {
                        put("titre", item.titre)
                        put("chemin", item.chemin)
                        put("actions", JsonArray(item.actions.map(::JsonPrimitive)))
                    }
                }))
                put("chemins", JsonArray(vue.menu.map { JsonPrimitive(it.chemin) }))
            }
        }
        "lister" -> resultat(service.lister()) { liste ->
            JsonArray(liste.map { objet("creneau" to it.creneau, "debut" to it.debut.toString(), "etat" to it.etat) })
        }
        "reserver" -> resultat(service.reserver(Demande("c1"))) { objet("creneau" to it.creneau, "etat" to it.etat) }
        "sortir" -> resultat(service.sortir()) { JsonNull }
        else -> error(cas.id)
    }
}
