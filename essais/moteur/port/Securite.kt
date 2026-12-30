package atelier.mobile.moteur

import io.ktor.client.engine.mock.MockEngine
import io.ktor.http.*

suspend fun securite(cible: String?): Int {
    val nom = "modifier/champs-en-erreur"
    if (cible != null && cible != nom) return corrections(cible)
    val entrer = operations.getValue("entrer")
    val modifier = operations.getValue("modifier")
    val moteur = MockEngine { req ->
        if (req.url.toString() == entrer.url) entrer.reponse(entrer.succes, connexion)(this)
        else modifier.reponse(403, """{"type":"urn:port:ferme","title":"$jeton","status":403,"errors":[{"field":"note","message":"Ne pas répéter $jeton"}]}""")(this)
    }
    val service = Service.creer(moteur)
    try {
        check(service.entrer(Entree("luc", "test")) is ResultatAppel.Succes)
        val erreur = service.modifier(Ordre("7"))
        assertion(nom, erreur is ResultatAppel.Refus && erreur.statut == 403 &&
            erreur.champs.singleOrNull()?.let { it.champ == "note" && it.message == "Ne pas répéter [masqué]" } == true)
        if (cible == null) println("VERT $nom")
        return 1 + corrections(cible)
    } finally {
        service.fermerTransport()
        moteur.close()
    }
}
