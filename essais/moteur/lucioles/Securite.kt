package atelier.mobile.moteur

import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.*
import java.io.IOException

private val entrer = operations.getValue("entrer")
private val lister = operations.getValue("lister")
private val sortir = operations.getValue("sortir")
private val reserver = operations.getValue("reserver")
private val autorisation = "Bearer $jeton"
private val revoque = """{"type":"urn:studio:identification","title":"Fin","status":401}"""

private suspend fun avecService(
    fil: MockRequestHandler,
    utiliser: suspend (Service) -> Unit,
) {
    val moteur = MockEngine(fil)
    val service = Service.creer(moteur)
    try {
        utiliser(service)
    } finally {
        service.fermerTransport()
        moteur.close()
    }
}

private fun MockRequestHandleScope.reponds(op: Operation, corps: String, statut: Int = op.succes) =
    op.reponse(statut, corps)(this)

private suspend fun Service.connecter() {
    check(entrer(Entree("luc", "test")) is ResultatAppel.Succes)
}

suspend fun securite(cible: String?): Int {
    var total = 0
    suspend fun verifier(nom: String, controle: suspend () -> Boolean) {
        if (cible != null && cible != nom) return
        val ok = withTimeout(20_000) { controle() }
        assertion(nom, ok)
        if (cible == null) println("VERT $nom")
        total++
    }

    verifier("session/menu-duplique") {
        val menu = """{"titre":${kotlinx.serialization.json.JsonPrimitive(longTexte)},"chemin":"/studio","actions":["reserver","reserver"]}"""
        val inconnu = """{"titre":"Ailleurs","chemin":"/inconnu","actions":[]}"""
        val corps = connexion.replaceAfter("\"menu\":", "[$menu,$menu,$inconnu],\"chemins\":[\"/studio\",\"/inconnu\"]}")
        var ok = false
        avecService({ reponds(entrer, corps) }) { service ->
            service.connecter()
            val vue = checkNotNull(service.session.value)
            ok = vue.menu.map { it.chemin } == listOf("/studio", "/studio", "/inconnu") &&
                vue.menu.first().actions == listOf("reserver", "reserver") && vue.menu.first().titre == longTexte &&
                vue.droits == setOf(Droit.STUDIO_RESERVER) && service.peut(Droit.STUDIO_RESERVER)
        }
        ok
    }

    for ((nom, code) in listOf("session/tardive" to 200, "session/ancien-401" to 401)) {
        verifier(nom) {
            val debut = CompletableDeferred<Unit>()
            val suite = CompletableDeferred<Unit>()
            var ok = false
            avecService({ req ->
                if (req.url.toString() == entrer.url) {
                    reponds(entrer, connexion)
                } else {
                    check(req.headers[HttpHeaders.Authorization] == autorisation)
                    debut.complete(Unit)
                    suite.await()
                    reponds(lister, if (code == 200) donnees.creneau else revoque, code)
                }
            }) { service ->
                coroutineScope {
                    service.connecter()
                    val ancienne = service.session.value
                    val appel = async { service.lister() }
                    debut.await()
                    service.connecter()
                    suite.complete(Unit)
                    ok = appel.await() === ResultatAppel.SessionFermee && service.peut(Droit.STUDIO_RESERVER) &&
                        service.session.value !== ancienne
                }
            }
            ok
        }
    }

    verifier("session/coupure-ecriture") {
        var envois = 0
        var ok = false
        avecService({ req ->
            if (req.url.toString() == entrer.url) reponds(entrer, connexion) else {
                check(lire(req.body.toByteArray().decodeToString()).mot("creneau") == "c1")
                envois++
                throw IOException("Coupure après réception")
            }
        }) { service ->
            service.connecter()
            ok = service.reserver(Demande("c1")) === ResultatAppel.Injoignable
        }
        envois == 1 && ok
    }

    verifier("session/reponse-illisible") {
        var ok = false
        avecService({ req ->
            if (req.url.toString() == entrer.url) reponds(entrer, connexion)
            else reponds(lister, "[illisi")
        }) { service ->
            service.connecter()
            ok = service.lister() == ResultatAppel.HorsContrat(200)
        }
        ok
    }

    verifier("session/secret") {
        var textes = ""
        avecService({ req ->
            if (req.url.toString() == entrer.url) reponds(entrer, connexion)
            else reponds(reserver, """{"type":"urn:studio:occupe","title":"$jeton","detail":"$jeton","status":409}""", 409)
        }) { service ->
            val ouverture = service.entrer(Entree("luc", "test"))
            val vue = checkNotNull(service.session.value)
            val refus = service.reserver(Demande("c1"))
            check(refus is ResultatAppel.Refus && refus.motif == Motif.OCCUPE)
            textes = listOf(ouverture, vue, vue.personne, vue.menu, vue.droits, refus, refus.motif, refus.champs).joinToString()
        }
        jeton !in textes
    }

    verifier("session/absence") {
        var envois = 0
        var ok = false
        avecService({ envois++; reponds(lister, donnees.creneau) }) { service ->
            ok = service.lister() === ResultatAppel.SessionFermee
        }
        ok && envois == 0
    }

    for ((nom, statut) in listOf("session/401" to 401, "session/403" to 403)) {
        verifier(nom) {
            var ok = false
            avecService({ req ->
                if (req.url.toString() == entrer.url) reponds(entrer, connexion)
                else reponds(reserver, """{"type":"${donnees.refus("reserver", statut)}","title":"Refus","status":$statut}""", statut)
            }) { service ->
                service.connecter()
                val res = service.reserver(Demande("c1"))
                ok = res is ResultatAppel.Refus && res.statut == statut &&
                    (if (statut == 401) service.session.value == null && !service.peut(Droit.STUDIO_RESERVER) else service.peut(Droit.STUDIO_RESERVER))
            }
            ok
        }
    }

    verifier("session/deconnexion-en-panne") {
        val arrive = CompletableDeferred<Unit>()
        val reprendre = CompletableDeferred<Unit>()
        var ok = false
        avecService({ req ->
            if (req.method.value == entrer.verbe) reponds(entrer, connexion) else {
                check(req.method.value == sortir.verbe && req.headers[HttpHeaders.Authorization] == autorisation)
                arrive.complete(Unit)
                reprendre.await()
                throw IOException("Injoignable")
            }
        }) { service ->
            coroutineScope {
                service.connecter()
                val depart = async { service.sortir() }
                arrive.await()
                val efface = service.session.value == null && !service.peut(Droit.STUDIO_RESERVER)
                reprendre.complete(Unit)
                ok = efface && depart.await() === ResultatAppel.Injoignable
            }
        }
        ok
    }

    verifier("session/redirection") {
        var envois = 0
        var ok = false
        avecService({ req ->
            if (req.url.toString() == entrer.url) reponds(entrer, connexion) else {
                envois++
                if (envois == 1) respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "${lister.url}/autre"))
                else reponds(lister, donnees.creneau)
            }
        }) { service ->
            service.connecter()
            ok = service.lister() == ResultatAppel.Injoignable
        }
        ok && envois == 1
    }

    verifier("session/annulation") {
        var annule = false
        avecService({ req ->
            if (req.url.toString() == entrer.url) reponds(entrer, connexion)
            else throw CancellationException("Annulation du faux service")
        }) { service ->
            service.connecter()
            try {
                service.lister()
            } catch (_: CancellationException) {
                annule = true
            }
        }
        annule
    }

    verifier("session/sortie-bornee") {
        var ok = false
        avecService({ req ->
            if (req.method == HttpMethod.Post) reponds(entrer, connexion) else {
                delay(17_000)
                reponds(sortir, "")
            }
        }) { service ->
            service.connecter()
            ok = service.sortir() === ResultatAppel.Injoignable && service.session.value == null
        }
        ok
    }
    return total + corrections(cible)
}
