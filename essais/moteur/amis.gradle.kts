
val socleDesEssais = configurations.testCompileClasspath.get().incoming.artifactView {
    componentFilter {
        it is org.gradle.api.artifacts.component.ModuleComponentIdentifier &&
            it.group == "io.github.app-builder-craft" && it.module == "socle"
    }
}.files

val amisPublies = files(socleDesEssais)

tasks.compileTestKotlin {
    val client = tasks.compileKotlin.flatMap { it.destinationDirectory }
    inputs.files(amisPublies)
    compilerOptions.freeCompilerArgs.add(
        amisPublies.elements.zip(client) { fichiers, classes ->
            val chemins = listOf(classes.asFile) + fichiers.map { it.asFile }
            "-Xfriend-paths=${chemins.joinToString(",") { it.absolutePath }}"
        }
    )
}
