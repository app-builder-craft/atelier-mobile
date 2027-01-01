package atelier.fabrication

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.gradle.api.DefaultTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

class Fabrication : Plugin<Project> {
    override fun apply(project: Project) {
        project.pluginManager.withPlugin("com.android.application") { frontiere(project) }
        project.pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
            project.tasks.register("fabriquerMoteur", Produire::class.java) { tache ->
                tache.pages.convention(project.providers.gradleProperty("pagesA2ui"))
                tache.divkit.convention(
                    project.providers.gradleProperty("pagesDivkit").map {
                        it == "true"
                    }.orElse(false)
                )
                tache.entrees.from(
                    project.layout.projectDirectory.file("session.json"),
                    project.fileTree("contrats") { it.include("*.json") }
                )
                tache.sortie.set(project.layout.buildDirectory.dir("generated/moteur"))
                tache.essais.set(project.layout.buildDirectory.dir("generated/essais-moteur"))
                tache.operations.set(project.layout.buildDirectory.file("generated/operations.tsv"))
            }
        }
    }
}

@CacheableTask
abstract class Produire : DefaultTask() {
    @get:Input
    @get:Optional
    abstract val pages: Property<String>

    @get:Input
    abstract val divkit: Property<Boolean>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val entrees: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val sortie: DirectoryProperty

    @get:OutputDirectory
    abstract val essais: DirectoryProperty

    @get:OutputFile
    abstract val operations: RegularFileProperty

    @TaskAction
    fun produire() {
        val fichiers = entrees.files.filter { it.isFile }
        val protocoles = fichiers.singleOrNull { it.parentFile.name != "contrats" }
        val contrats = fichiers.filter { it.parentFile.name == "contrats" }.sortedBy { it.name }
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
        val collisions = clients.groupBy { it.identifiant }.filterValues { it.size > 1 }.keys
        require(collisions.isEmpty()) { "collision des noms de services : $collisions" }
        if (multiple) {
            require(
                clients.none {
                    it.identifiant in
                        setOf(
                            "session", "etape", "fil", "creer", "peut", "fermerTransport",
                            "adresses", "permetPage", "raccorder", "appareil", "fermerSession",
                            "actualiserSession", "reprendreSession",
                            "suivreSession", "sessionVivante"
                        )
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
        val droits = nommerDroits(clients.flatMap { it.droitsDeclares }.distinct())
        val session = protocoles?.let { contexte("session.json") { Session(clients, lire(it)) } }
        clients.forEach {
            it.droits = droits
            it.session = session
        }

        val lecteur = pages.orNull?.let {
            configurerPages(it, contrats, clients, session, divkit.get())
        }
        val sources = clients.associate { client ->
            val chemin = if (multiple) "${client.identifiant}/Client.kt" else "Service.kt"
            chemin to contexte(client.identifiant) { client.rendre(lecteur) }
        }.toMutableMap()
        if (multiple) sources["Service.kt"] = entree(clients, session, droits, lecteur)
        if (clients.size == 1) {
            sources["Service.kt"] = sources.getValue("Service.kt") + enumDroits(droits)
        }

        val dossierEssais = essais.get().asFile
        dossierEssais.deleteRecursively()
        dossierEssais.mkdirs()
        clients.forEach { client ->
            dossierEssais.resolve("${client.identifiant}Essai.kt").writeText(client.essai())
        }
        val index = clients.flatMap { it.appels.toList() }.toMap().toMutableMap()
        session?.repriseIndex?.let { cible ->
            index["atelier/mobile/moteur/Service actualiserSession"] = index.getValue(cible)
        }
        operations.get().asFile.writeText(
            index.entries.joinToString("\n") { (appel, valeur) ->
                "$appel\t$valeur"
            }
        )

        val dossier = sortie.get().asFile
        dossier.deleteRecursively()
        dossier.mkdirs()
        sources.forEach { (chemin, source) ->
            dossier.resolve(chemin).apply { parentFile.mkdirs() }.writeText(source)
        }
    }
}

private fun entree(
    clients: List<Contrat>,
    session: Session?,
    droits: Map<String, String>,
    pages: Pages?
): String {
    val declarations = clients.joinToString("\n    ") {
        "val ${membre(
            it.identifiant
        )} = ${it.paquet}.Client(fil, adresses.getValue(${q(it.identifiant)}))"
    }
    return enTete("atelier.mobile.moteur") + enumDroits(droits) +
        "\n${service(session, clients, pages)}\n    $declarations\n}\n"
}
