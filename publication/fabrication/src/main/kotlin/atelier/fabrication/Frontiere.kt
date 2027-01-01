package atelier.fabrication

import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.dsl.Lint
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.ScopedArtifacts
import org.gradle.api.Project
import org.gradle.api.artifacts.FileCollectionDependency
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.artifacts.type.ArtifactTypeDefinition
import org.gradle.api.file.Directory
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.bundling.Jar
import org.gradle.api.tasks.testing.Test
import org.gradle.process.CommandLineArgumentProvider
import org.gradle.testing.jacoco.plugins.JacocoTaskExtension

abstract class ClassesInterface : Jar() {
    @get:Classpath
    abstract val classesEnJars: ListProperty<RegularFile>

    @get:Classpath
    abstract val classesEnDossiers: ListProperty<Directory>
}

internal fun frontiere(projet: Project) = with(projet) {
    pluginManager.apply("jacoco")
    val groupe = "io.github.app-builder-craft"
    val libs = extensions.getByType(VersionCatalogsExtension::class.java).named("libs")
    val version = libs.findVersion("atelier").get().requiredVersion
    val interdites = configurations.create("forbiddenApis") { it.isCanBeConsumed = false }
    dependencies.add(interdites.name, libs.findLibrary("forbidden-apis").get())
    dependencies.add("lintChecks", "$groupe:regles-lint:$version")
    val android = extensions.getByType(ApplicationAndroidComponentsExtension::class.java)
    val exceptions = setOf(
        "AndroidGradlePluginVersion",
        "GradleDependency",
        "NewerVersionAvailable",
        "OldTargetApi"
    )
    fun exigerLint(lint: Lint) {
        require(
            lint.disable.all { it in exceptions } &&
                lint.checkOnly.isEmpty() && lint.informational.isEmpty() &&
                lint.baseline == null && lint.lintConfig == null &&
                !file("lint.xml").isFile && !rootProject.file("lint.xml").isFile
        ) {
            "Lint de l’atelier : configuration locale affaiblie."
        }
    }
    android.finalizeDsl { dsl ->
        dsl.buildTypes.getByName("debug").enableUnitTestCoverage = true
        val lint = dsl.lint
        exigerLint(lint)
        lint.abortOnError = true
        lint.warningsAsErrors = true
        lint.checkDependencies = true
        lint.disable.addAll(exceptions)
    }
    val avecContrats = rootProject.fileTree("moteur/contrats") { it.include("*.json") }
        .files.isNotEmpty()
    val avecPages = providers.gradleProperty("pagesA2ui").isPresent
    val noms = buildList {
        add("frontiere.signatures")
        if (avecContrats) add("frontiere-service.signatures")
        if (avecPages) add("frontiere-pages.signatures")
    }
    val signatures = tasks.register("extraireFrontiere") { tache ->
        val dossier = layout.buildDirectory.dir("intermediates/frontiere/signatures")
        tache.inputs.property("signatures", noms)
        tache.inputs.property(
            "contenu",
            noms.map {
                requireNotNull(Fabrication::class.java.getResource("/atelier/$it")).readText()
            }
        )
        tache.outputs.dir(dossier)
        tache.doLast {
            val destination = dossier.get().asFile
            noms.forEach { nom ->
                requireNotNull(Fabrication::class.java.getResourceAsStream("/atelier/$nom")).use {
                    destination.resolve(nom).outputStream().use(it::copyTo)
                }
            }
        }
    }
    val verifier = tasks.register("verifierFrontiere")
    val essaisJvm = tasks.withType(Test::class.java).matching { it.name == "testDebugUnitTest" }
    essaisJvm.configureEach { test ->
        val agent = test.extensions.getByType(JacocoTaskExtension::class.java)
        // Le chargeur de Robolectric ne conserve pas l’emplacement du bytecode.
        agent.isEnabled = true
        agent.isIncludeNoLocationClasses = true
        agent.excludes = listOf("jdk.internal.*")
    }
    android.onVariants { variante ->
        val suffixe = variante.name.replaceFirstChar { it.uppercaseChar() }
        val permissions = tasks.register(
            "verifierAutorisations$suffixe",
            VerifierAutorisations::class.java
        ) {
            it.manifeste.set(variante.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            it.declaration.from(layout.projectDirectory.file("autorisations.txt"))
            it.avecContrats.set(avecContrats)
        }
        verifier.configure { it.dependsOn(permissions) }
        tasks.matching {
            it.name in setOf("package$suffixe", "package${suffixe}Bundle", "test${suffixe}UnitTest")
        }.configureEach { it.dependsOn(permissions) }
        val compilation = variante.compileConfiguration
        val execution = variante.runtimeConfiguration
        val configurations = listOf(compilation, execution)
        configurations.forEach { configuration ->
            configuration.resolutionStrategy.activateDependencyLocking()
            configuration.incoming.beforeResolve {
                val declarees = configuration.allDependencies
                require(declarees.none { it is FileCollectionDependency }) {
                    "Frontière : les bibliothèques locales sont interdites dans l’interface."
                }
                require(
                    declarees.filterIsInstance<ProjectDependency>().all {
                        it.path ==
                            ":moteur-android"
                    }
                ) {
                    "Frontière : l’interface ne dépend que du module :moteur-android."
                }
            }
            configuration.incoming.afterResolve {
                val atelier = configuration.incoming.resolutionResult.allComponents
                    .mapNotNull { it.moduleVersion }.filter { it.group == groupe }
                require(atelier.all { it.version == version }) {
                    "Verrou de l’atelier incohérent : version demandée $version, résolu $atelier."
                }
                require(
                    !avecContrats || atelier.any {
                        it.name == "socle"
                    }
                ) { "Socle absent du graphe." }
            }
        }
        val plateforme = android.sdkComponents.bootClasspath
        val bibliotheques = compilation.incoming.artifactView {
            it.attributes.attribute(
                ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE,
                "android-classes-jar"
            )
        }.files
        val classes = tasks.register("classesInterface$suffixe", ClassesInterface::class.java) {
            val archives = it.classesEnJars.map { jars -> jars.map { jar -> zipTree(jar.asFile) } }
            it.from(archives) { copie -> copie.exclude("META-INF/MANIFEST.MF") }
            it.from(it.classesEnDossiers)
            it.archiveFileName.set("${variante.name}.jar")
            it.destinationDirectory.set(layout.buildDirectory.dir("intermediates/frontiere"))
        }
        variante.artifacts.forScope(ScopedArtifacts.Scope.PROJECT)
            .use(classes)
            .toGet(
                ScopedArtifact.CLASSES,
                ClassesInterface::classesEnJars,
                ClassesInterface::classesEnDossiers
            )
        val archive = classes.flatMap { it.archiveFile }
        if (variante.name == "debug") {
            tasks.register("verifierComposables", VerifierComposables::class.java) { tache ->
                tache.dependsOn("createDebugUnitTestCoverageReport")
                tache.archive.set(archive)
                tache.rapport.set(
                    layout.buildDirectory.file("reports/coverage/test/debug/report.xml")
                )
                tache.sources.from(fileTree("src/main") { it.include("**/*.kt") })
                tache.racine.set(rootProject.layout.projectDirectory)
            }
        }
        if (variante.buildType == "release") {
            val validations =
                setOf("package$suffixe", "package${suffixe}Bundle", "test${suffixe}UnitTest")
            tasks.matching {
                it.name in validations
            }.configureEach { it.dependsOn("verifierComposables") }
        }
        val fichiers = layout.buildDirectory.dir(
            "intermediates/frontiere/signatures"
        ).map { dossier ->
            noms.map { dossier.file(it).asFile }
        }
        val controle = tasks.register("verifierFrontiere$suffixe", JavaExec::class.java) {
            it.dependsOn(signatures)
            it.classpath = interdites
            it.mainClass.set("de.thetaphi.forbiddenapis.cli.CliMain")
            it.inputs.files(fichiers)
            it.inputs.file(archive)
            it.inputs.files(plateforme, bibliotheques).withPropertyName("classpathAndroid")
            it.argumentProviders.add(
                CommandLineArgumentProvider {
                    fichiers.get().flatMap { fichier -> listOf("--signaturesfile", fichier.path) } +
                        listOf(
                            "--classpath",
                            files(plateforme, bibliotheques).asPath,
                            "--dir",
                            archive.get().asFile.path
                        )
                }
            )
        }
        verifier.configure { it.dependsOn(controle) }
        tasks.matching { it.name == "package$suffixe" }.configureEach { it.dependsOn(controle) }
    }
    tasks.named("check").configure { it.dependsOn(verifier, "verifierComposables") }
}
