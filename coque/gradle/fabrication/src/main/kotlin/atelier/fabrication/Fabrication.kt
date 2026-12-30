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
                project.layout.projectDirectory.files("contrat.json", "session.json")
            )
            tache.sortie.set(project.layout.buildDirectory.dir("generated/moteur"))
        }
    }
}

@CacheableTask
abstract class Produire : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val entrees: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val sortie: DirectoryProperty

    @TaskAction
    fun produire() {
        fun lire(nom: String) = entrees.files.single { it.name == nom }.takeIf { it.isFile }?.let {
            contexte(nom) { Json.parseToJsonElement(it.readText()).jsonObject }
        }
        val dossier = sortie.get().asFile
        val contrat = lire("contrat.json")
        val session = lire("session.json")
        require(contrat != null || session == null) { "session.json exige contrat.json" }
        val source = contrat?.let { Contrat(it, session, logger::warn).rendre() }
        dossier.deleteRecursively()
        dossier.mkdirs()
        if (source != null) dossier.resolve("Service.kt").writeText(source)
    }
}
