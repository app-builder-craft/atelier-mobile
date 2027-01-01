package atelier.fabrication

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction

@CacheableTask
abstract class ProduireRaccord : DefaultTask() {
    @get:Input
    abstract val adresses: MapProperty<String, String>

    @get:Input
    abstract val pages: Property<Boolean>

    @get:OutputDirectory
    abstract val sortie: DirectoryProperty

    @TaskAction
    fun produire() {
        val entrees = adresses.get().toSortedMap().entries
            .joinToString(", ") { (nom, url) -> "${q(nom)} to ${q(url)}" }
        val source = requireNotNull(javaClass.getResourceAsStream("/atelier/MoteurAndroid.kt.txt"))
            .bufferedReader().use { it.readText() }
        sortie.file("MoteurAndroid.kt").get().asFile.apply {
            parentFile.mkdirs()
            writeText(
                source.replace("@ADRESSES@", "mapOf($entrees)")
                    .replace("@PAGES@", pages.get().toString())
            )
        }
    }
}
