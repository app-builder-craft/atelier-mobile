import atelier.fabrication.Produire
import atelier.fabrication.VerifierAppels
import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.HostTestBuilder
import com.android.build.api.variant.ScopedArtifacts

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    id("atelier.fabrication-moteur") apply false
}

val avecContrats = rootProject.fileTree("moteur/contrats") { include("*.json") }.files.isNotEmpty()
val avecAdressesLocales = providers.gradlePropertiesPrefixedBy("adresseLocale.").get().isNotEmpty()

android {
    namespace = "atelier.mobile.interfaceui"
    compileSdk {
        version = release(libs.versions.compileSdk.get().toInt())
    }
    buildToolsVersion = libs.versions.buildTools.get()

    defaultConfig {
        applicationId = providers.gradleProperty("identifiant").get()
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 1
        versionName = "1.0"
        manifestPlaceholders["reseau"] = "@xml/securite_reseau"
    }

    androidResources {
        generateLocaleConfig = true
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    lint {
        warningsAsErrors = true
        // Une version publiée ailleurs ne doit pas rendre rouge un projet qui n’a pas changé.
        disable += setOf(
            "AndroidGradlePluginVersion",
            "GradleDependency",
            "NewerVersionAvailable",
            "OldTargetApi"
        )
    }
}

val forbiddenApis = configurations.create("forbiddenApis") {
    isCanBeConsumed = false
}

dependencyLocking {
    lockMode = LockMode.STRICT
}

dependencies {
    implementation(project(":moteur-android"))
    implementation(platform(libs.compose.bom))
    implementation(libs.activity.compose)
    implementation(libs.splashscreen)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)

    testImplementation(libs.junit)
    lintChecks(libs.lint.regles)
    forbiddenApis(libs.forbidden.apis)
}

abstract class ClassesInterface : Jar() {
    @get:Classpath
    abstract val classesEnJars: ListProperty<RegularFile>

    @get:Classpath
    abstract val classesEnDossiers: ListProperty<Directory>
}

val verifierFrontiere = tasks.register("verifierFrontiere")
val verifierAppels = tasks.register<VerifierAppels>("verifierAppels") {
    onlyIf { avecContrats }
}
val fabrication = if (avecContrats) {
    evaluationDependsOn(":moteur").tasks.named<Produire>("fabriquerMoteur")
} else {
    null
}
val signatures = files("frontiere.signatures")
if (avecContrats) signatures.from("frontiere-service.signatures")
val fichiersDePolitique = fileTree("src") {
    include("**/res/xml*/securite_reseau*.xml", "**/res/xml*/exclusions_sauvegarde.xml")
}

androidComponents.onVariants { variante ->
    val reseauLocal = variante.buildType == "debug" && avecContrats && avecAdressesLocales
    if (reseauLocal) {
        variante.manifestPlaceholders.put("reseau", "@xml/securite_reseau_locale")
        variante.sources.res?.addStaticSourceDirectory("src/local/res")
    }
    val compilation = variante.compileConfiguration
    compilation.resolutionStrategy.activateDependencyLocking()
    compilation.incoming.beforeResolve {
        val dependances = compilation.allDependencies
        require(dependances.none { it is FileCollectionDependency }) {
            "Frontière : les bibliothèques locales sont interdites dans l’interface."
        }
        val projets = dependances.filterIsInstance<ProjectDependency>()
        require(projets.all { it.path == ":moteur-android" }) {
            "Frontière : l’interface ne dépend que du module :moteur-android."
        }
    }

    val suffixe = variante.name.replaceFirstChar { it.uppercaseChar() }
    val manifeste = variante.artifacts.get(SingleArtifact.MERGED_MANIFEST)
    tasks.withType<Test>().matching { it.name == "test${suffixe}UnitTest" }.configureEach {
        inputs.file(manifeste)
        inputs.files(fichiersDePolitique)
        systemProperty("manifeste", manifeste.get().asFile)
        systemProperty("avecContrats", avecContrats)
        systemProperty(
            "reseauLocal",
            reseauLocal
        )
        inputs.property("avecContrats", avecContrats)
        inputs.property(
            "reseauLocal",
            reseauLocal
        )
        testLogging {
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }

    val plateforme = androidComponents.sdkComponents.bootClasspath
    val bibliotheques = compilation.incoming.artifactView {
        attributes.attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "android-classes-jar")
    }.files
    val classes = tasks.register<ClassesInterface>("classesInterface$suffixe") {
        val archives = classesEnJars.map { jars -> jars.map { zipTree(it.asFile) } }
        from(archives) {
            exclude("META-INF/MANIFEST.MF")
        }
        from(classesEnDossiers)
        archiveFileName.set("${variante.name}.jar")
        destinationDirectory.set(layout.buildDirectory.dir("intermediates/frontiere"))
    }
    variante.artifacts.forScope(ScopedArtifacts.Scope.PROJECT)
        .use(classes)
        .toGet(
            ScopedArtifact.CLASSES,
            ClassesInterface::classesEnJars,
            ClassesInterface::classesEnDossiers
        )

    val archive = classes.flatMap { it.archiveFile }
    if (avecContrats) verifierAppels.configure { this.classes.from(archive) }
    if (avecContrats && variante.buildType == "debug") {
        val testJvm = "test${suffixe}UnitTest"
        val journaux = layout.buildDirectory.dir("essais/appels")
        tasks.withType<Test>().matching { it.name == testJvm }.configureEach {
            outputs.dir(journaux)
            systemProperty("atelier.journaux", journaux.get().asFile.absolutePath)
            doFirst {
                val dossier = journaux.get().asFile
                dossier.deleteRecursively()
                dossier.mkdirs()
            }
        }
        verifierAppels.configure {
            operations.set(fabrication!!.flatMap { it.operations })
            this.journaux.set(journaux)
            dependsOn(testJvm)
        }
        val jvm = variante.hostTests[HostTestBuilder.UNIT_TEST_TYPE]
        listOfNotNull(jvm, variante.androidTest).forEach { test ->
            test.sources.kotlin?.addGeneratedSourceDirectory(
                fabrication!!,
                Produire::essais
            )
        }
    }
    val controle = tasks.register<JavaExec>("verifierFrontiere$suffixe") {
        classpath = forbiddenApis
        mainClass = "de.thetaphi.forbiddenapis.cli.CliMain"
        inputs.files(signatures)
        inputs.file(archive)
        inputs.files(plateforme, bibliotheques).withPropertyName("classpathAndroid")
        argumentProviders.add(
            CommandLineArgumentProvider {
                signatures.files.flatMap { listOf("--signaturesfile", it.path) } + listOf(
                    "--classpath",
                    files(plateforme, bibliotheques).asPath,
                    "--dir",
                    archive.get().asFile.path
                )
            }
        )
    }
    verifierFrontiere.configure { dependsOn(controle) }
    // Contrôler les classes avant de produire l’APK, y compris depuis Android Studio.
    tasks.matching { it.name == "package$suffixe" }.configureEach {
        dependsOn(controle)
    }
}

tasks.named("check") { dependsOn(verifierFrontiere) }

if (avecContrats) apply(from = "essais.gradle.kts")
