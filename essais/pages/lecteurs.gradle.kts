
dependencies {
    add("testDebugImplementation", libs.a2ui.engine)
    add("testDebugImplementation", libs.compose.material3.a2ui)
    if (providers.gradleProperty("pagesDivkit").orNull == "true") {
        add("testDebugImplementation", libs.divkit.compose)
        add("testDebugImplementation", libs.coil.core)
    }
}

androidComponents.onVariants(androidComponents.selector().withBuildType("debug")) { variante ->
    val classesLecteur = variante.compileConfiguration.incoming.artifactView {
        componentFilter {
            it is org.gradle.api.artifacts.component.ModuleComponentIdentifier &&
                it.group == "io.github.app-builder-craft" && it.module.startsWith("pages-")
        }
        attributes.attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "android-classes-jar")
    }.files

    tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>()
        .matching { it.name == "compileDebugUnitTestKotlin" }.configureEach {
            inputs.files(classesLecteur)
            compilerOptions.freeCompilerArgs.add(
                classesLecteur.elements.map { "-Xfriend-paths=${it.single().asFile.absolutePath}" }
            )
        }
}
