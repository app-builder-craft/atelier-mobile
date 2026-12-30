package atelier.mobile.moteur

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.http.encodedPath
import kotlinx.coroutines.*

private val media = headersOf(HttpHeaders.ContentType, "application/json")
private val saisie = Entree("luc", "MotSecret9")

suspend fun corrections(cible: String?): Int {
    var total = 0
    suspend fun verifier(nom: String, cas: suspend () -> Boolean) {
        if (cible != null && cible != nom) return
        assertion(nom, withTimeout(5_000) { cas() })
        if (cible == null) println("VERT $nom")
        total++
    }

    verifier("connexion/jeton") {
        val engine = MockEngine { req ->
            if (req.method == HttpMethod.Get) {
                check(req.headers[HttpHeaders.Authorization] == "Bearer 12|fictif")
                respond(donnees.creneau, HttpStatusCode.OK, media)
            } else {
                respond(connexion.replace(jeton, "12|fictif"), HttpStatusCode.OK, media)
            }
        }
        val service = Service.creer(engine)
        try {
            service.entrer(saisie) is ResultatAppel.Succes && service.lister() is ResultatAppel.Succes
        } finally {
            service.fermerTransport()
            engine.close()
        }
    }

    verifier("connexion/titre-vide") {
        val engine = MockEngine { respond(connexion.replace("\"T\"", "\"\""), HttpStatusCode.OK, media) }
        val service = Service.creer(engine)
        try {
            service.entrer(saisie) is ResultatAppel.Succes &&
                service.session.value?.menu?.single()?.let { it.titre == "" && it.actions == listOf("reserver") } == true
        } finally {
            service.fermerTransport()
            engine.close()
        }
    }

    verifier("connexion/ecran-disparu") {
        val arrive = CompletableDeferred<Unit>()
        val suite = CompletableDeferred<Unit>()
        val fin = CompletableDeferred<Unit>()
        val engine = MockEngine { req ->
            if (req.method == HttpMethod.Delete) {
                check(req.headers[HttpHeaders.Authorization] == "Bearer $jeton")
                arrive.complete(Unit)
                suite.await()
                fin.complete(Unit)
                respond("", HttpStatusCode.NoContent)
            } else respond(connexion, HttpStatusCode.OK, media)
        }
        val service = Service.creer(engine)
        try {
            coroutineScope {
                check(service.entrer(saisie) is ResultatAppel.Succes)
                val ecran = launch { service.sortir() }
                arrive.await()
                check(service.session.value == null)
                ecran.cancel()
                val parti = withTimeoutOrNull(500) { ecran.join(); true } == true
                suite.complete(Unit)
                parti && withTimeoutOrNull(1000) { fin.await(); true } == true
            }
        } finally {
            service.fermerTransport()
            engine.close()
        }
    }

    verifier("ecriture/corps-ignore") {
        val engine = MockEngine { req ->
            if (req.method == HttpMethod.Delete) {
                respond("""{"message":"ok"}""", HttpStatusCode.OK, media)
            } else respond(connexion, HttpStatusCode.OK, media)
        }
        val service = Service.creer(engine)
        try {
            check(service.entrer(saisie) is ResultatAppel.Succes)
            service.sortir() is ResultatAppel.Succes
        } finally {
            service.fermerTransport()
            engine.close()
        }
    }

    verifier("ecriture/201") {
        val engine = MockEngine { req ->
            if (req.url.encodedPath == "/reservations") {
                respond("""{"creneau":"c1","etat":"réservé"}""", HttpStatusCode.Created, media)
            } else respond(connexion, HttpStatusCode.OK, media)
        }
        val service = Service.creer(engine)
        try {
            check(service.entrer(saisie) is ResultatAppel.Succes)
            (service.reserver(Demande("c1")) as? ResultatAppel.Succes)?.valeur?.creneau == "c1"
        } finally {
            service.fermerTransport()
            engine.close()
        }
    }

    verifier("connexion/concurrence-et-secret") {
        val premiere = CompletableDeferred<Unit>()
        val suite = CompletableDeferred<Unit>()
        val engine = MockEngine { req ->
            val luc = "luc" in req.body.toByteArray().decodeToString()
            if (luc) {
                premiere.complete(Unit)
                suite.await()
            }
            respond(if (luc) connexion else connexion.replace("luc", "eve"), HttpStatusCode.OK, media)
        }
        val service = Service.creer(engine)
        try {
            coroutineScope {
                val ancien = async { service.entrer(saisie) }
                premiere.await()
                val entree = service.entrer(Entree("eve", "test"))
                suite.complete(Unit)
                entree is ResultatAppel.Succes && ancien.await() === ResultatAppel.SessionFermee &&
                    service.session.value?.personne?.identifiant == "eve" && "MotSecret9" !in saisie.toString()
            }
        } finally {
            service.fermerTransport()
            engine.close()
        }
    }

    verifier("session/refresh") { rafraichissement() }
    return total
}

private suspend fun rafraichissement(): Boolean = coroutineScope {
    val stockage = object : StockageSession {
        var octets: ByteArray? = null
        override fun lire() = octets
        override fun ecrire(octets: ByteArray) { this.octets = octets }
        override fun effacer() { octets = null }
    }
    val arrive = CompletableDeferred<Unit>()
    val suite = CompletableDeferred<Unit>()
    val lectureRecue = CompletableDeferred<Unit>()
    val repondreLecture = CompletableDeferred<Unit>()
    var retenirLecture = true
    var retour = connexion.substringAfter(",").let { "{$it" }.replace("luc", "eve")
        .replace("\"reserver\"", "\"lire\"").replace("\"T\"", "\"Menu actualisé\"")
    var transmis: String? = null
    var refuse = false
    val moteur = MockEngine { req ->
        val chemin = req.url.encodedPath
        if (chemin != "/sessions") transmis = req.headers[HttpHeaders.Authorization]
        when (chemin) {
            "/sessions" -> respond(connexion, HttpStatusCode.OK, media)
            "/session-courante" -> {
                arrive.complete(Unit)
                suite.await()
                respond(retour, HttpStatusCode.OK, media)
            }
            else -> {
                if (retenirLecture) {
                    lectureRecue.complete(Unit)
                    repondreLecture.await()
                }
                if (refuse) respond("", HttpStatusCode.Unauthorized)
                else respond(donnees.creneau, HttpStatusCode.OK, media)
            }
        }
    }
    val initial = Service.raccorder(moteur, emptyMap(), stockage)
    val repris = try {
        check(initial.entrer(saisie) is ResultatAppel.Succes)
        Service.raccorder(moteur, emptyMap(), stockage)
    } finally {
        initial.fermerTransport()
    }
    try {
        val maj = async { repris.reprendreSession() }
        arrive.await()
        val disponible = repris.peut(Droit.STUDIO_RESERVER) &&
            repris.session.value?.menu?.single()?.actions == listOf("reserver")
        val lecture = async { repris.lister() }
        lectureRecue.await()
        suite.complete(Unit)
        maj.await()
        retenirLecture = false
        repondreLecture.complete(Unit)
        val lectureConservee = lecture.await() is ResultatAppel.Succes
        val vue = repris.session.value
        val actualise = vue?.personne?.identifiant == "eve" && vue.menu.single().titre == "Menu actualisé" &&
            vue.menu.single().actions == listOf("lire") && !repris.peut(Droit.STUDIO_RESERVER) &&
            repris.lister() is ResultatAppel.Succes && transmis == "Bearer $jeton"
        retour = "{\"jeton\":\"2|neuf\"," + retour.removePrefix("{")
        val tourne = repris.actualiserSession() is ResultatAppel.Succes &&
            repris.lister() is ResultatAppel.Succes && transmis == "Bearer 2|neuf"
        refuse = true
        val refus = repris.lister()
        disponible && lectureConservee && actualise && tourne && refus is ResultatAppel.Refus && refus.statut == 401 &&
            repris.session.value == null && stockage.lire() == null
    } finally {
        repris.fermerTransport()
        moteur.close()
    }
}
