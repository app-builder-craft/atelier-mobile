package atelier.mobile.moteur

import android.content.ContentResolver
import android.content.Context
import android.content.Curseur
import android.net.Uri
import atelier.mobile.android.lireFichier
import atelier.mobile.android.transportHttp
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.delay

private suspend fun avecServeur(
    traiter: (HttpExchange) -> Unit,
    jouer: suspend (Service) -> Boolean
): Boolean {
    val serveur = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val workers = Executors.newCachedThreadPool()
    serveur.executor = workers
    serveur.createContext("/") { req ->
        req.use {
            if (req.requestURI.path == "/sessions") {
                req.requestBody.readAllBytes()
                req.repondre(200, connexion)
            } else traiter(req)
        }
    }
    serveur.start()
    val moteur = transportHttp(setOf("127.0.0.1"))
    val service = Service.raccorder(moteur, mapOf("port" to "http://127.0.0.1:${serveur.address.port}"), null)
    try {
        check(service.entrer(Entree("luc", "test")) is ResultatAppel.Succes)
        return jouer(service)
    } finally {
        service.fermerTransport()
        moteur.close()
        serveur.stop(0)
        workers.shutdownNow()
    }
}

private fun HttpExchange.repondre(code: Int, texte: String = "") {
    if (texte.isEmpty()) {
        sendResponseHeaders(code, -1)
    } else {
        val octets = texte.encodeToByteArray()
        responseHeaders.set("Content-Type", "application/json")
        sendResponseHeaders(code, octets.size.toLong())
        responseBody.write(octets)
    }
}

suspend fun fichierActif(): Boolean {
    val taille = 12 * 1024 * 1024
    val produits = AtomicInteger()
    var ouvertures = 0
    val contenu = Context(object : ContentResolver() {
        override fun getType(uri: Uri): String? = null
        override fun query(uri: Uri, colonnes: Array<String>, selection: String?, arguments: Array<String>?, tri: String?): Curseur? {
            check(colonnes.contentEquals(arrayOf("_display_name")))
            return null
        }
        override fun openInputStream(uri: Uri): InputStream {
            ouvertures++
            return object : InputStream() {
                override fun read(): Int = if (produits.get() == taille) -1 else produits.getAndIncrement() % 251
                override fun read(octets: ByteArray, debut: Int, longueur: Int): Int {
                    val position = produits.get()
                    val bloc = minOf(longueur, taille - position)
                    if (bloc == 0) return -1
                    for (i in 0 until bloc) octets[debut + i] = ((position + i) % 251).toByte()
                    produits.addAndGet(bloc)
                    return bloc
                }
            }
        }
    })
    val fichier = contenu.lireFichier(Uri("content")) ?: return false
    if (ouvertures != 0 || fichier.nom != "fichier" || fichier.type != "application/octet-stream") return false

    var recu = false
    return avecServeur({ req ->
        check(req.requestURI.path == "/preuve" && req.requestMethod == "POST")
        val limite = req.requestHeaders.getFirst("Content-Type").substringAfter("boundary=")
        val source = req.requestBody.buffered()
        val entete = StringBuilder()
        while (!entete.endsWith("\r\n\r\n") && entete.length < 2048) {
            val octet = source.read()
            check(octet >= 0)
            entete.append(octet.toChar())
        }
        check(entete.contains("filename=\"fichier\"") && entete.contains("application/octet-stream"))
        check(produits.get() < taille)
        val bloc = ByteArray(512 * 1024)
        repeat(taille / bloc.size) { numero ->
            check(source.readNBytes(bloc, 0, bloc.size) == bloc.size)
            check(bloc.indices.all { i -> bloc[i] == ((numero * bloc.size + i) % 251).toByte() })
            Thread.sleep(720)
        }
        check(source.readAllBytes().decodeToString() == "\r\n--$limite--\r\n")
        recu = true
        req.repondre(204)
    }) { service ->
        val debut = TimeSource.Monotonic.markNow()
        val resultat = service.deposer(fichier)
        resultat is ResultatAppel.Succes && recu && ouvertures == 1 && debut.elapsedNow() > 15.seconds
    }
}

suspend fun serveurMuet(): Boolean {
    val attendu = CountDownLatch(1)
    return avecServeur({ req ->
        check(req.requestURI.path == "/ordre")
        req.requestBody.readAllBytes()
        attendu.await(19, TimeUnit.SECONDS)
        req.repondre(204)
    }) { service ->
        try {
            val debut = TimeSource.Monotonic.markNow()
            val retour = service.modifier(Ordre("7"))
            retour === ResultatAppel.Injoignable && debut.elapsedNow() in 13.seconds..18.seconds
        } finally {
            attendu.countDown()
        }
    }
}

suspend fun ecritureUnique(): Boolean {
    var portLecture = 0
    var portEcriture = 0
    val ecritures = AtomicInteger()
    return avecServeur({ req ->
        when (req.requestURI.path) {
            "/navires" -> {
                portLecture = req.remoteAddress.port
                req.repondre(200, """{"navires":[]}""")
            }
            "/ordre" -> {
                check(req.requestBody.readAllBytes().decodeToString() == """{"id":"7"}""")
                if (ecritures.incrementAndGet() == 1) portEcriture = req.remoteAddress.port
                else req.repondre(204)
                // close() coupe la première écriture après avoir lu son corps, sans réponse.
            }
            else -> error("Route inattendue")
        }
    }) { service ->
        check(service.parcourir() is ResultatAppel.Succes)
        val retour = service.modifier(Ordre("7"))
        retour === ResultatAppel.Injoignable && ecritures.get() == 1 && portLecture == portEcriture
    }
}

suspend fun refusSansRelance(): Boolean {
    val ecritures = AtomicInteger()
    return avecServeur({ req ->
        check(req.requestURI.path == "/ordre")
        req.requestBody.readAllBytes()
        if (ecritures.incrementAndGet() == 1) {
            req.responseHeaders.set("Retry-After", "0")
            req.repondre(503, """{"message":"Service occupé"}""")
        } else req.repondre(204)
    }) { service ->
        val retour = service.modifier(Ordre("7"))
        retour is ResultatAppel.Refus && retour.statut == 503 && ecritures.get() == 1
    }
}

// Un serveur ferme sans prévenir une connexion restée inactive.
private fun repondrePuisFermer(client: Socket) = client.use {
    val source = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
    val route = source.readLine() ?: return@use
    var taille = 0
    generateSequence { source.readLine()?.takeIf(String::isNotEmpty) }.forEach { entete ->
        if (entete.startsWith("content-length:", ignoreCase = true)) {
            taille = entete.substringAfter(':').trim().toInt()
        }
    }
    repeat(taille) { source.read() }
    val corps = if ("/navires" in route) """{"navires":[]}""" else connexion
    val octets = corps.encodeToByteArray()
    client.getOutputStream().apply {
        write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${octets.size}\r\n\r\n".encodeToByteArray())
        write(octets)
        flush()
    }
    Thread.sleep(200)
}

suspend fun lectureApresPause(): Boolean {
    val serveur = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    thread(isDaemon = true) {
        while (true) {
            val client = runCatching { serveur.accept() }.getOrNull() ?: break
            thread(isDaemon = true) { repondrePuisFermer(client) }
        }
    }
    val moteur = transportHttp(setOf("127.0.0.1"))
    val service = Service.raccorder(moteur, mapOf("port" to "http://127.0.0.1:${serveur.localPort}"), null)
    try {
        check(service.entrer(Entree("luc", "test")) is ResultatAppel.Succes)
        delay(1.seconds)
        return service.parcourir() is ResultatAppel.Succes
    } finally {
        service.fermerTransport()
        moteur.close()
        serveur.close()
    }
}
