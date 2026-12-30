package atelier.fabrication

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.gradle.api.DefaultTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

class Fabrication : Plugin<Project> {
    override fun apply(project: Project) {
        project.tasks.register("fabriquerMoteur", Produire::class.java) { tache ->
            tache.entrees.from(
                project.layout.projectDirectory.files("contrat.json", "session.json"),
                project.fileTree("contrats") { it.include("*.json") }
            )
            tache.sortie.set(project.layout.buildDirectory.dir("generated/moteur"))
        }
    }
}

@CacheableTask
abstract class Produire : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val entrees: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val sortie: DirectoryProperty

    @TaskAction
    fun produire() {
        val fichiers = entrees.files.filter { it.isFile }
        val historique = fichiers.singleOrNull {
            it.name == "contrat.json" &&
                it.parentFile.name != "contrats"
        }
        val protocoles = fichiers.singleOrNull {
            it.name == "session.json" &&
                it.parentFile.name != "contrats"
        }
        val declarations = fichiers.filter { it.parentFile.name == "contrats" }.sortedBy { it.name }
        require(historique == null || declarations.isEmpty()) {
            "contrat.json et contrats/ sont deux entrées exclusives"
        }
        val contrats = listOfNotNull(historique).plus(declarations)
        require(contrats.isNotEmpty() || protocoles == null) { "session.json exige un contrat" }
        fun lire(fichier: java.io.File) = contexte(fichier.name) {
            Json.parseToJsonElement(fichier.readText()).jsonObject
        }
        val multiple = contrats.size > 1
        val clients = contrats.map {
            require(it.nameWithoutExtension.matches(Regex("[a-z][a-z0-9]*(?:[-_][a-z0-9]+)*"))) {
                "nom de service Kotlin invalide : ${it.name}"
            }
            val nomClient = if (multiple) {
                nom(
                    it.nameWithoutExtension
                ).replaceFirstChar(Char::lowercaseChar)
            } else {
                it.nameWithoutExtension
            }
            contexte(it.name) { Contrat(lire(it), nomClient, multiple, logger::warn) }
        }
        if (multiple) {
            val collisions = clients.groupBy { it.identifiant }.filterValues { it.size > 1 }.keys
            require(collisions.isEmpty()) { "collision des noms de services : $collisions" }
            require(
                clients.none {
                    it.identifiant in
                        setOf("session", "etape", "fil", "creer", "peut", "fermerTransport")
                }
            ) {
                "nom de service réservé"
            }
            require(
                clients.map {
                    it.id
                }.distinct().size == clients.size
            ) { "identifiants de contrat dupliqués" }
        }
        val droits = nommerDroits(
            clients.flatMap { it.droitsDeclares }.distinct(),
            historique != null
        )
        val session = protocoles?.let { contexte("session.json") { Session(clients, lire(it)) } }
        clients.forEach {
            it.droits = droits
            it.session = session
        }

        val sources = clients.associate { client ->
            val chemin = if (multiple) "${client.identifiant}/Client.kt" else "Service.kt"
            chemin to contexte(client.identifiant) { client.rendre() }
        }.toMutableMap()
        if (multiple) sources["Service.kt"] = entree(clients, session, droits)
        if (clients.size ==
            1
        ) {
            sources["Service.kt"] = sources.getValue("Service.kt") + enumDroits(droits)
        }

        val dossier = sortie.get().asFile
        dossier.deleteRecursively()
        dossier.mkdirs()
        sources.forEach { (chemin, source) ->
            dossier.resolve(chemin).apply { parentFile.mkdirs() }.writeText(source)
        }
    }
}

private fun entree(clients: List<Contrat>, session: Session?, droits: Map<String, String>): String {
    val sujet = session?.let { "${it.proprietaire.paquet}.${it.sujet}" } ?: "Nothing"
    val declarations = clients.joinToString("\n    ") {
        "val ${membre(it.identifiant)} = ${it.paquet}.Client(fil)"
    }
    return enTete("atelier.mobile.moteur") + enumDroits(droits) + """
        |
        |class Service private constructor(moteur: HttpClientEngine) {
        |    internal companion object {
        |        @JvmSynthetic
        |        fun creer(moteur: HttpClientEngine) = Service(moteur)
        |    }
        |    private val fil = Fil<$sujet, Droit>(moteur)
        |    val session: StateFlow<SessionActive<$sujet, Droit>?> = fil.session
        |    val etape: StateFlow<EtapeConnexion?> = fil.etape
        |    fun peut(droit: Droit): Boolean = fil.peut(droit)
        |    @JvmSynthetic
        |    internal fun fermerTransport() = fil.fermer()
        |    $declarations
        |}
        |
    """.trimMargin()
}
