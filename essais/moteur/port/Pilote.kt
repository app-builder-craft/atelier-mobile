package atelier.mobile.moteur

import kotlinx.serialization.json.*

internal object donnees {
    val nombre = 24
    val chemin = "port"
    val action = "modifier"
    val curseur = "u+ /?&=é"
    private val navire = """{"jour":"2032-02-29","arrivee":"2032-02-29T14:15:00+02:00","etat":"mer","quai":null}"""
    private val page = """{"navires":[$navire],"suivant":"$curseur"}"""
    val succes = mapOf("parcourir" to page, "deposer" to "", "modifier" to "", "simuler" to """{"numero":"OK"}""")

    fun requete(id: String, note: JsonElement?) = when (id) {
        "modifier", "simuler" -> buildJsonObject { put("id", "7"); if (note != null) put("note", note) }
        else -> null
    }

    fun code(motif: Motif) = (motif as Motif.Code).code
    fun refus(id: String, statut: Int) = "urn:port:ferme"

    fun cas() = listOf(
        Cas("modifier", "modifier/null", note = JsonNull),
        Cas("modifier", "modifier/texte", note = JsonPrimitive("à quai")),
        Cas("simuler", "simuler/attente", """{"delai":42}"""),
        Cas("simuler", "simuler/deux", """{"numero":"OK","delai":42}""", attendu = horsContrat),
        Cas("simuler", "simuler/aucune", "{}", attendu = horsContrat),
        Cas("parcourir", "parcourir/sans-quai", page.replace(""","quai":null""", ""), attendu = horsContrat),
        Cas("parcourir", "parcourir/suivant-null", """{"navires":[],"suivant":null}""", attendu = horsContrat),
        Cas("simuler", "simuler/autre-cle", """{"numero":"OK","extra":1}""", attendu = horsContrat),
        Cas("parcourir", "parcourir/extension", page.replace("""{"jour"""", """{"futur":42,"jour""""),
            attendu = lire(page.replace("14:15:00+02:00", "12:15:00Z"))),
        Cas("parcourir", "parcourir/enum", page.replace("\"mer\"", "\"cale\"")),
        Cas("parcourir", "parcourir/valeurs-libres",
            page.replace("\"mer\"", "\"$longTexte\"").replace("\"quai\":null", "\"quai\":\"courriel-invalide\"")
                .replace("""{"jour"""", """{"futur":42,"jour""""),
            attendu = lire(page.replace("14:15:00+02:00", "12:15:00Z")
                .replace("\"mer\"", "\"$longTexte\"").replace("\"quai\":null", "\"quai\":\"courriel-invalide\""))),
        Cas("simuler", "simuler/nombre-entre-guillemets", """{"delai":"42"}""", attendu = horsContrat),
        Cas("parcourir", "parcourir/texte-numerique", page.replace("\"mer\"", "42"), attendu = horsContrat),
        Cas("deposer", "deposer/fichier-long", octets = grandFichier),
        Cas("modifier", "modifier/note-longue", note = JsonPrimitive(longTexte)),
        Cas("parcourir", "parcourir/curseur-majuscule", """{"navires":[]}""", curseur = "U+ É /?&=R"),
    )

    suspend fun appeler(service: Service, cas: Cas): JsonElement {
        val note = cas.note?.let { Champ.Present(if (it == JsonNull) null else it.jsonPrimitive.content) } ?: Champ.Absent
        return when (cas.id) {
            "parcourir" -> resultat(service.parcourir(cas.curseur)) { page ->
                buildJsonObject {
                    put("navires", JsonArray(page.navires.map { navire ->
                        buildJsonObject {
                            put("jour", navire.jour.toString())
                            put("arrivee", navire.arrivee.toString())
                            put("etat", navire.etat)
                            put("quai", navire.quai?.let(::JsonPrimitive) ?: JsonNull)
                        }
                    }))
                    page.suivant?.let { put("suivant", it) }
                }
            }
            "deposer" -> resultat(service.deposer("a.bin", cas.octets)) { JsonNull }
            "modifier" -> resultat(service.modifier(Ordre("7", note))) { JsonNull }
            "simuler" -> resultat(service.simuler(Ordre("7", note))) {
                when (it) {
                    is Resultat.EnAccord -> buildJsonObject { put("numero", it.valeur.numero) }
                    is Resultat.EnAttente -> buildJsonObject { put("delai", it.valeur.delai) }
                }
            }
            else -> error(cas.id)
        }
    }
}
