package atelier.mobile.moteur

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.sse.SSE
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodedPath
import io.ktor.http.headersOf
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Test

private const val SECRET = "Jeton-A-Garder-Secret-601"

class SessionVivanteTest {
    @Test
    fun changementsEtReprises() = runBlocking {
        FauxService().use { faux ->
            val stockage = Memoire()
            val reseau = MutableStateFlow(true)
            val service = faux.ouvrir(stockage)
            try {
                check(service.entrer(Entree("temoin", "mot")).let { it is ResultatAppel.Succes })
                check(service.actualiserSession() is ResultatAppel.Succes)
                val initial = service.session.value
                check(initial != null && service.actualiserSession() is ResultatAppel.Succes)
                check(service.session.value === initial && faux.conditions.get() == 1) {
                    "304 doit garder le même aperçu"
                }
                check(initial.cheminsInconnus(setOf("/studio")) == setOf("/futur")) {
                    "Le chemin inconnu doit être signalé"
                }
                check(!service.permetPage("/sans-menu")) { "La page absente du menu doit être refusée" }
                check(service.permetPage("/studio", Droit.STUDIO_RESERVER))

                coroutineScope {
                    var suivi = launch { service.suivreSession(reseau) }
                    try {
                        attendre { faux.flux.get() == 1 && faux.conditions.get() >= 2 }
                        delay(300)
                        val lecture = faux.conditions.get()
                        check(withTimeoutOrNull(3_000) {
                            attendre { faux.conditions.get() > lecture }
                        } != null) { "Le minuteur doit relire avec un flux sain" }

                        mesurer("droit retire") {
                            faux.changer(droit = false)
                            check(withTimeoutOrNull(1_500) {
                                service.session.first { it != null && Droit.STUDIO_RESERVER !in it.droits }
                            } != null) { "Le signal doit devancer le minuteur" }
                        }
                        check(!service.peut(Droit.STUDIO_RESERVER))
                        check(!service.permetPage("/studio", Droit.STUDIO_RESERVER) && service.permetPage("/studio")) {
                            "Les droits requis de la page doivent être vérifiés"
                        }
                        check(service.reserver(Demande("absent")) === ResultatAppel.DroitManquant)
                        check(faux.ecritures.get() == 0)

                        mesurer("droit ajoute") {
                            faux.changer(droit = true)
                            service.session.first { it != null && Droit.STUDIO_RESERVER in it.droits }
                        }
                        check(service.peut(Droit.STUDIO_RESERVER))

                        mesurer("page retiree") {
                            faux.changer(page = false)
                            service.session.first { it?.menu?.none { choix -> choix.chemin == "/studio" } == true }
                        }
                        check(!service.permetPage("/studio"))
                        check(!service.peut(Droit.STUDIO_RESERVER))

                        mesurer("signal coupe") {
                            faux.couperSignal()
                            faux.changer(page = true, signaler = false)
                            service.session.first { it?.menu?.any { choix -> choix.chemin == "/studio" } == true }
                        }
                        faux.signalDisponible = true
                        attendre { faux.flux.get() == 1 }
                        mesurer("signal perdu") {
                            faux.changer(droit = false, signaler = false)
                            service.session.first { it != null && Droit.STUDIO_RESERVER !in it.droits }
                        }
                        faux.changer(droit = true)
                        service.session.first { it != null && Droit.STUDIO_RESERVER in it.droits }

                        val avantRefus = faux.conditions.get()
                        attendre { faux.conditions.get() > avantRefus }
                        mesurer("refus d'ecriture") {
                            faux.changer(droit = false, signaler = false)
                            val retour = service.reserver(Demande("absent"))
                            check(retour is ResultatAppel.Refus && retour.statut == 403)
                            check(withTimeoutOrNull(1_500) {
                                service.session.first { it != null && Droit.STUDIO_RESERVER !in it.droits }
                            } != null) { "Le 403 doit déclencher une relecture" }
                        }
                        check(faux.ecritures.get() == 1)

                        suivi.cancelAndJoin()
                        attendre { faux.flux.get() == 0 }
                        val avant = faux.lectures.get()
                        faux.changer(droit = true, signaler = false)
                        delay(2_100)
                        check(faux.lectures.get() == avant)
                        mesurer("retour premier plan") {
                            suivi = launch { service.suivreSession(reseau) }
                            service.session.first { it != null && Droit.STUDIO_RESERVER in it.droits }
                        }

                        // Couper un flux ouvert : sinon le service peut le compter après la coupure.
                        attendre { faux.flux.get() == 1 }
                        reseau.value = false
                        check(withTimeoutOrNull(3_000) {
                            attendre { faux.flux.get() == 0 }
                            delay(300)
                            faux.flux.get() == 0
                        } == true) { "La perte du réseau doit fermer le flux" }
                        faux.changer(droit = false, signaler = false)
                        check(stockage.lire() != null && service.peut(Droit.STUDIO_RESERVER))
                        mesurer("reseau revenu") {
                            reseau.value = true
                            service.session.first { it != null && Droit.STUDIO_RESERVER !in it.droits }
                        }

                        attendre { faux.flux.get() == 1 }
                        mesurer("compte coupe") {
                            faux.changer(actif = false)
                            service.session.first { it == null }
                        }
                        check(stockage.lire() == null && !service.peut(Droit.STUDIO_RESERVER))
                        check(faux.requetesIncorrectes.get() == 0)
                    } finally {
                        suivi.cancelAndJoin()
                    }
                }
            } finally {
                service.fermerTransport()
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun dixMinutesHorsLigne() = runTest {
        val projection = """{"changer":false,"confirmation":"ok","permissions":[],"personne":{"identifiant":"temoin"},"chemins":["/studio"],"menu":""" +
            """[{"titre":"Studio","chemin":"/studio","actions":["reserver"]}]}"""
        val entree = "{\"jeton\":\"$SECRET\"," + projection.removePrefix("{")
        val media = headersOf(HttpHeaders.ContentType, "application/json")
        var lectures = 0
        var statut = HttpStatusCode.ServiceUnavailable
        val moteur = MockEngine(MockEngineConfig().apply {
            dispatcher = StandardTestDispatcher(testScheduler)
            addHandler { requete ->
                when {
                    requete.method == HttpMethod.Post -> respond(entree, HttpStatusCode.OK, media)
                    requete.url.encodedPath == "/session-courante" -> {
                        lectures++
                        respond(projection.replace("\"reserver\"", "\"lire\""), statut, media)
                    }
                    else -> respond("", HttpStatusCode.ServiceUnavailable)
                }
            }
        })
        val stockage = Memoire()
        val initial = Service.raccorder(moteur, emptyMap(), stockage)
        try {
            check(initial.entrer(Entree("temoin", "mot")) is ResultatAppel.Succes)
            val session = initial.session.value
            check(initial.actualiserSession() is ResultatAppel.Refus)
            check(initial.session.value === session)
        } finally {
            initial.fermerTransport()
        }
        val repris = Service.raccorder(moteur, emptyMap(), stockage)
        val reseau = MutableStateFlow(false)
        val suivi = launch { repris.suivreSession(reseau) }
        try {
            val apercu = checkNotNull(repris.session.value)
            check(repris.peut(Droit.STUDIO_RESERVER))
            advanceTimeBy(600_000)
            runCurrent()
            check(repris.session.value === apercu && repris.peut(Droit.STUDIO_RESERVER)) {
                "La projection et le droit doivent rester après dix minutes hors ligne"
            }
            check(lectures == 1)
            statut = HttpStatusCode.OK
            reseau.value = true
            repris.session.first { it != null && Droit.STUDIO_RESERVER !in it.droits }
            check(!repris.peut(Droit.STUDIO_RESERVER))
        } finally {
            suivi.cancelAndJoin()
            repris.fermerTransport()
            moteur.close()
        }
    }

    @Test
    fun refusDuSignal() = runBlocking {
        FauxService().use { faux ->
            val stockage = Memoire()
            val service = faux.ouvrir(stockage)
            try {
                check(service.entrer(Entree("temoin", "mot")) is ResultatAppel.Succes)
                for (code in listOf(403, 429, 503, 401)) {
                    faux.statutSignal = code
                    val avant = faux.ouvertures.get()
                    val suivi = launch { service.suivreSession(MutableStateFlow(true)) }
                    try {
                        if (code == 401) {
                            check(withTimeoutOrNull(2_000) {
                                service.session.first { it == null }
                                stockage.lire() == null
                            } == true) { "Le 401 du signal doit effacer la session" }
                            check(faux.ouvertures.get() == avant + 1)
                        } else {
                            attendre { faux.ouvertures.get() >= avant + 2 }
                            check(service.peut(Droit.STUDIO_RESERVER) && stockage.lire() != null)
                        }
                    } finally {
                        suivi.cancelAndJoin()
                    }
                }
            } finally {
                service.fermerTransport()
            }
        }
    }

    @Test
    fun refusDuSignalAncien() = runBlocking {
        val moteur = MockEngine { respond("{}", headers = headersOf(HttpHeaders.ContentType, "application/json")) }
        val fil = Fil<Personne, Droit>(moteur, null)
        try {
            val resultat = fil.appel(
                "entrer", "POST", { "/sessions" }, null, false, Unit, { _, _ -> Unit },
                "https://temoin.example", ActionSession(ouverture = true)
            ) {
                it.ouvrir(Connexion(SECRET, SessionActive(Personne("nouvelle"), emptyList(), emptySet()), emptyList()))
            }
            check(resultat is ResultatAppel.Succes)
            fil.invalider(0)
            check(fil.session.value?.personne == Personne("nouvelle")) {
                "Le 401 d’un ancien signal doit laisser la nouvelle session"
            }
        } finally {
            fil.fermer()
            moteur.close()
        }
    }

    @Test
    fun delaiDesReconnexions() = runBlocking {
        FauxService().use { faux ->
            val service = faux.ouvrir(Memoire())
            try {
                check(service.entrer(Entree("temoin", "mot")) is ResultatAppel.Succes)
                faux.signauxBrefs = 4
                val suivi = launch { service.suivreSession(MutableStateFlow(true)) }
                try {
                    withTimeout(65_000) {
                        while (faux.instantsSignal.size < 5) delay(10)
                        val instants = faux.instantsSignal.toList()
                        check(instants[4] - instants[3] >= 4.seconds) {
                            "Le relis initial ne doit pas réinitialiser le délai"
                        }
                        delay(10_500)
                        val fermeture = TimeSource.Monotonic.markNow()
                        faux.fermerFlux()
                        check(withTimeoutOrNull(3_500) {
                            while (faux.instantsSignal.size < 6) delay(10)
                            faux.instantsSignal.last() - fermeture < 3.5.seconds
                        } == true) { "Un battement tardif doit réinitialiser le délai" }
                    }
                } finally {
                    suivi.cancelAndJoin()
                }
            } finally {
                service.fermerTransport()
            }
        }
    }

    @Test
    fun relectureLenteEtSignauxFusionnes() = runBlocking {
        FauxService().use { faux ->
            val service = faux.ouvrir(Memoire())
            val moteur = OkHttp.create()
            val http = HttpClient(moteur) { install(SSE) }
            try {
                check(service.entrer(Entree("temoin", "mot")) is ResultatAppel.Succes)
                faux.signalInitial = false
                faux.delaiLecture = 6_000
                val suivi = SuiviSession(http, Int.MAX_VALUE.toLong() / 1_000, MutableStateFlow(0L), { SECRET }, {})
                val resultats = LinkedBlockingQueue<ResultatAppel<Unit, Motif>>()
                val travail = launch {
                    suivi.suivre(MutableStateFlow(true), faux.adresse + "/signal") {
                        resultats.offer(service.actualiserSession())
                    }
                }
                try {
                    attendre { faux.flux.get() == 1 && faux.picLectures.get() == 1 }
                    faux.delaiLecture = 0
                    repeat(20) { faux.changer(droit = false) }
                    attendre { faux.signauxRelis.get() == 20 }
                    check(faux.lectures.get() == 0)
                    attendre { resultats.size >= 2 }
                    check(resultats.remove() is ResultatAppel.Succes) {
                        "Une relecture de six secondes doit aboutir"
                    }
                    check(resultats.remove() is ResultatAppel.Succes && !service.peut(Droit.STUDIO_RESERVER))
                    delay(350)
                    check(faux.lectures.get() == 2 && faux.picLectures.get() == 1) {
                        "Les signaux doivent laisser une seule relecture en attente"
                    }
                } finally {
                    travail.cancelAndJoin()
                }
            } finally {
                http.close()
                moteur.close()
                service.fermerTransport()
            }
        }
    }

    @Test
    fun relecturesSerialisees() = runBlocking {
        FauxService().use { faux ->
            val service = faux.ouvrir(Memoire())
            try {
                check(service.entrer(Entree("temoin", "mot")) is ResultatAppel.Succes)
                faux.delaiLecture = 200
                coroutineScope {
                    List(5) { async { service.actualiserSession() } }.awaitAll().forEach {
                        check(it is ResultatAppel.Succes)
                    }
                }
                check(faux.picLectures.get() == 1) { "Une seule relecture doit partir à la fois" }
            } finally {
                service.fermerTransport()
            }
        }
    }

    @Test
    fun cacheEtValidateurLiesAUneSession() = runBlocking {
        FauxService().use { faux ->
            val stockage = Memoire()
            faux.ouvrir(stockage).let { service ->
                try {
                    check(service.entrer(Entree("temoin", "mot")) is ResultatAppel.Succes)
                    check(service.actualiserSession() is ResultatAppel.Succes)
                } finally {
                    service.fermerTransport()
                }
            }
            faux.ouvrir(stockage).let { repris ->
                try {
                    check(repris.peut(Droit.STUDIO_RESERVER))
                    check(repris.actualiserSession() is ResultatAppel.Succes && faux.conditions.get() == 0)
                    check(repris.actualiserSession() is ResultatAppel.Succes && faux.conditions.get() == 1)
                    check(repris.entrer(Entree("temoin", "mot")) is ResultatAppel.Succes)
                    check(repris.actualiserSession() is ResultatAppel.Succes && faux.conditions.get() == 1) {
                        "Une nouvelle ouverture doit repartir sans validateur"
                    }
                    faux.changer(actif = false)
                    repris.reprendreSession()
                    check(repris.session.value == null && stockage.lire() == null) {
                        "Le 401 doit effacer l’aperçu restauré"
                    }
                } finally {
                    repris.fermerTransport()
                }
            }
        }
    }
}

private suspend fun attendre(condition: () -> Boolean) = withTimeout(8_000) {
    while (!condition()) delay(10)
}

private suspend fun mesurer(nom: String, changement: suspend () -> Unit) {
    val debut = TimeSource.Monotonic.markNow()
    withTimeout(8_000) { changement() }
    println("$nom \t${debut.elapsedNow().inWholeMilliseconds} ms")
}

private class Memoire : StockageSession {
    @Volatile private var octets: ByteArray? = null
    override fun lire() = octets
    override fun ecrire(octets: ByteArray) { this.octets = octets }
    override fun effacer() { octets = null }
}

private class FauxService : AutoCloseable {
    private data class Projection(val droit: Boolean, val page: Boolean, val actif: Boolean, val version: Int)

    @Volatile private var projection = Projection(true, true, true, 1)
    @Volatile var signalDisponible = true
    val requetesIncorrectes = AtomicInteger()
    val lectures = AtomicInteger()
    private val lecturesEnCours = AtomicInteger()
    val picLectures = AtomicInteger()
    @Volatile var delaiLecture: Long = 0
    val conditions = AtomicInteger()
    val ecritures = AtomicInteger()
    val flux = AtomicInteger()
    val ouvertures = AtomicInteger()
    @Volatile var statutSignal = 200
    @Volatile var signauxBrefs = 0
    @Volatile var signalInitial = true
    val signauxRelis = AtomicInteger()
    val instantsSignal = LinkedBlockingQueue<TimeSource.Monotonic.ValueTimeMark>()
    private val signaux = LinkedBlockingQueue<String>()
    private val executor = Executors.newCachedThreadPool()
    private val moteurs = mutableListOf<HttpClientEngine>()
    private val serveur = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        this.executor = this@FauxService.executor
        createContext("/") { echange ->
            echange.use {
                val chemin = it.requestURI.toString()
                val entree = chemin == "/sessions" && it.requestMethod == "POST"
                val autorisation = it.requestHeaders.getFirst("Authorization")
                val valide = if (entree) autorisation == null else autorisation == "Bearer $SECRET"
                if (!valide || "?" in chemin || SECRET in chemin) {
                    requetesIncorrectes.incrementAndGet()
                    envoyer(it, 400)
                } else {
                    traiter(it, chemin, entree)
                }
            }
        }
        start()
    }

    val adresse get() = "http://127.0.0.1:${serveur.address.port}"

    fun ouvrir(stockage: StockageSession): Service {
        val moteur = OkHttp.create().also(moteurs::add)
        return Service.raccorder(moteur, mapOf("studio" to adresse), stockage)
    }

    fun changer(
        droit: Boolean = projection.droit,
        page: Boolean = projection.page,
        actif: Boolean = projection.actif,
        signaler: Boolean = true
    ) {
        projection = Projection(droit, page, actif, projection.version + 1)
        if (signaler) signaux.offer("relis")
    }

    fun couperSignal() {
        signalDisponible = false
        fermerFlux()
    }

    fun fermerFlux() {
        signaux.offer("fermer")
    }

    private fun traiter(echange: HttpExchange, chemin: String, entree: Boolean) {
        val vue = projection
        when {
            entree -> envoyer(echange, 200, corps(vue, connexion = true))
            chemin == "/session-courante" -> {
                val delai = delaiLecture
                picLectures.accumulateAndGet(lecturesEnCours.incrementAndGet(), ::maxOf)
                try {
                    if (delai > 0) Thread.sleep(delai)
                    relire(echange, vue)
                } finally {
                    lecturesEnCours.decrementAndGet()
                }
            }
            chemin == "/reservations" -> {
                ecritures.incrementAndGet()
                envoyer(echange, 403)
            }
            chemin == "/signal" -> transmettre(echange)
            else -> envoyer(echange, 404)
        }
    }

    private fun relire(echange: HttpExchange, vue: Projection) {
        lectures.incrementAndGet()
        val tag = "\"version-${vue.version}\""
        val condition = echange.requestHeaders.getFirst("If-None-Match")
        if (!vue.actif) {
            envoyer(echange, 401)
        } else {
            echange.responseHeaders.set("ETag", tag)
            if (condition == tag) {
                conditions.incrementAndGet()
                envoyer(echange, 304)
            } else {
                envoyer(echange, 200, corps(vue))
            }
        }
    }

    private fun transmettre(echange: HttpExchange) {
        val numero = ouvertures.incrementAndGet()
        val statut = if (signalDisponible) statutSignal else 503
        if (statut != 200) {
            envoyer(echange, statut)
            return
        }
        echange.responseHeaders.set("Content-Type", "text/event-stream")
        echange.sendResponseHeaders(200, 0)
        flux.incrementAndGet()
        instantsSignal.offer(TimeSource.Monotonic.markNow())
        try {
            var signal: String? = if (signalInitial) "relis" else null
            while (signal != "fermer") {
                val trame = if (signal == "relis") "event: relis\ndata:\n\n" else ": battement\n\n"
                echange.responseBody.write(trame.encodeToByteArray())
                echange.responseBody.flush()
                if (signal == "relis") signauxRelis.incrementAndGet()
                if (numero <= signauxBrefs) break
                signal = signaux.poll(40, TimeUnit.MILLISECONDS)
            }
        } catch (_: IOException) {
            // Le client a quitté le premier plan ou a perdu son réseau.
        } finally {
            flux.decrementAndGet()
        }
    }

    private fun corps(vue: Projection, connexion: Boolean = false): String {
        val champs = if (connexion) "\"jeton\":\"$SECRET\"," else ""
        val droit = if (vue.droit) "\"reserver\"" else ""
        val page = if (vue.page) """{"titre":"Studio","chemin":"/studio","actions":[$droit]},""" else ""
        return """{${champs}"changer":false,"confirmation":"ok","permissions":[],"personne":{"identifiant":"temoin"},"chemins":["/studio","/futur","/sans-menu"],"menu":[${page}{"titre":"Futur","chemin":"/futur","actions":[]}]}"""
    }

    private fun envoyer(echange: HttpExchange, code: Int, corps: String = "") {
        val donnees = corps.encodeToByteArray()
        if (donnees.isNotEmpty()) echange.responseHeaders.set("Content-Type", "application/json")
        echange.sendResponseHeaders(code, if (donnees.isEmpty()) -1 else donnees.size.toLong())
        if (donnees.isNotEmpty()) echange.responseBody.write(donnees)
    }

    override fun close() {
        moteurs.forEach { it.close() }
        serveur.stop(0)
        executor.shutdownNow()
    }
}
