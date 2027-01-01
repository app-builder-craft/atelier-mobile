import atelier.fabrication.Produire
import atelier.fabrication.VerifierAppels
import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.HostTestBuilder
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ModuleComponentSelector
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.artifacts.result.UnresolvedDependencyResult
import org.gradle.api.attributes.Attribute
import org.gradle.testing.jacoco.plugins.JacocoTaskExtension

plugins {
    alias(libs.plugins.android.application)
    jacoco
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.atelier.fabrication)
}

kotlin {
    compilerOptions {
        allWarningsAsErrors = true
    }
}

val avecContrats = rootProject.fileTree("moteur/contrats") { include("*.json") }.files.isNotEmpty()
val avecAdressesLocales = providers.gradlePropertiesPrefixedBy("adresseLocale.").get().isNotEmpty()
val languesLivrees = sortedSetOf("fr") + file("src/main/res").listFiles().orEmpty()
    .filter { it.isDirectory && it.resolve("strings.xml").isFile }
    .mapNotNull { dossier ->
        val suffixe = dossier.name.removePrefix("values-")
        suffixe.takeIf {
            it.matches(Regex("b[+][a-z]{2,3}([+][A-Z][a-z]{3})?([+]([A-Z]{2}|[0-9]{3}))?")) ||
                it.matches(Regex("[a-z]{2}(-r[A-Z]{2})?"))
        }
    }.sorted()

android {
    namespace = "atelier.mobile.interfaceui"
    compileSdk {
        version = release(libs.versions.compileSdk.get().toInt()) {
            minorApiLevel = libs.versions.compileSdkMinor.get().toInt()
        }
    }
    buildToolsVersion = libs.versions.buildTools.get()

    defaultConfig {
        applicationId = providers.gradleProperty("identifiant").get()
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 1
        versionName = "1.0"
        manifestPlaceholders["reseau"] = "@xml/securite_reseau"
        val balises = languesLivrees.joinToString(",") {
            it.removePrefix("b+").replace('+', '-').replace(Regex("-r(?=[A-Z]{2}$)"), "-")
        }
        buildConfigField("String", "LANGUES_LIVREES", "\"$balises\"")
    }

    defaultConfig.testInstrumentationRunner = "atelier.mobile.essai.LanceurEssais"
    testOptions.unitTests.isIncludeAndroidResources = true
    sourceSets.maybeCreate("testDebug").resources.directories.add("src/essais-jvm/resources")
    testOptions.managedDevices.localDevices.create("accessibilite") {
        device = "Pixel 6"
        apiLevel = 36
        systemImageSource = "google"
    }

    androidResources {
        generateLocaleConfig = true
        // Les langues des bibliothèques ne sont pas des langues de l’application.
        localeFilters += languesLivrees
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildTypes {
        debug { enableUnitTestCoverage = true }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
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
}

val verifierAppels = tasks.register<VerifierAppels>("verifierAppels") {
    onlyIf { avecContrats }
}
val fabrication = if (avecContrats) {
    evaluationDependsOn(":moteur").tasks.named<Produire>("fabriquerMoteur")
} else {
    null
}
val fichiersDePolitique = fileTree("src") {
    include("**/res/xml*/securite_reseau*.xml", "**/res/xml*/exclusions_sauvegarde.xml")
}

androidComponents.onVariants { variante ->
    val reseauLocal = variante.buildType == "debug" && avecContrats && avecAdressesLocales
    if (reseauLocal) {
        variante.manifestPlaceholders.put("reseau", "@xml/securite_reseau_locale")
        variante.sources.res?.addStaticSourceDirectory("src/local/res")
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

    if (avecContrats) {
        val classes = tasks.named<atelier.fabrication.ClassesInterface>("classesInterface$suffixe")
        verifierAppels.configure { this.classes.from(classes.flatMap { it.archiveFile }) }
    }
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
    }
    if (variante.buildType == "debug") {
        val jvm = variante.hostTests[HostTestBuilder.UNIT_TEST_TYPE]
        val appareil = variante.androidTest
        jvm?.sources?.kotlin?.addStaticSourceDirectory("src/essais-jvm/kotlin")
        appareil?.sources?.kotlin?.addStaticSourceDirectory("src/essais-android/kotlin")
        listOfNotNull(jvm, appareil).forEach { test ->
            test.sources.kotlin?.addStaticSourceDirectory("src/essais/kotlin")
            if (fabrication != null) {
                test.sources.kotlin?.addStaticSourceDirectory("src/essais-service/kotlin")
                test.sources.kotlin?.addGeneratedSourceDirectory(fabrication, Produire::essais)
            } else {
                test.sources.kotlin?.addStaticSourceDirectory("src/essais-sans-service/kotlin")
            }
        }
    }
}

// Le framework d’accessibilité apporte Guava, qui contient déjà ListenableFuture.
configurations.matching { "AndroidTest" in it.name }.configureEach {
    exclude(group = "com.google.guava", module = "listenablefuture")
}
val sdkRobolectric = configurations.create("androidRobolectric") {
    isCanBeConsumed = false
    isTransitive = false
}
dependencies {
    constraints {
        // AndroidX Test partage les dépendances installées dans l’application debug.
        add("debugImplementation", "androidx.concurrent:concurrent-futures:1.2.0")
    }
    add(sdkRobolectric.name, libs.sdk.robolectric)
    listOf("testDebugImplementation", "androidTestImplementation").forEach { cible ->
        add(cible, platform(libs.compose.bom))
        add(cible, libs.compose.ui.test.junit4)
        add(cible, libs.androidx.test.core)
        add(cible, libs.androidx.test.junit)
        if (avecContrats) {
            add(cible, libs.ktor.mock)
            add(cible, libs.serialization.json)
        }
    }
    add("testDebugImplementation", libs.robolectric)
    add("androidTestImplementation", libs.androidx.test.runner)
    add("androidTestImplementation", libs.compose.ui.test.junit4.accessibility)
}
tasks.withType<Test>().configureEach {
    extensions.findByType<JacocoTaskExtension>()?.apply {
        // Le chargeur de Robolectric ne conserve pas l’emplacement du bytecode.
        isIncludeNoLocationClasses = true
        excludes = listOf("jdk.internal.*")
    }
    inputs.files(sdkRobolectric)
    systemProperty("robolectric.offline", "true")
    doFirst {
        // Robolectric ouvre le chemin encodé du SDK quand il contient des espaces.
        systemProperty(
            "robolectric.dependency.dir",
            sdkRobolectric.singleFile.parentFile.absolutePath
        )
    }
}

tasks.register("verrouiller") {
    doLast {
        listOf("debug", "release").forEach { variante ->
            listOf("CompileClasspath", "RuntimeClasspath").forEach { usage ->
                configurations.getByName("$variante$usage").incoming.resolutionResult
                    .allDependencies.forEach { dependance ->
                        if (dependance is UnresolvedDependencyResult) throw dependance.failure
                    }
            }
        }
    }
}

tasks.register("inventaireBibliotheques") {
    doLast {
        fun modules(configuration: Configuration) = configuration.incoming.artifactView {
            componentFilter { it is ModuleComponentIdentifier }
        }.artifacts.artifacts.map { it.id.componentIdentifier }
            .filterIsInstance<ModuleComponentIdentifier>().toSet()

        val runtime = configurations.getByName("releaseRuntimeClasspath")
        val projetsMoteur = setOf(":moteur", ":moteur-android")
        val groupeAtelier = "io.github.app-builder-craft"
        val racines = runtime.incoming.resolutionResult.allDependencies
            .filterIsInstance<ResolvedDependencyResult>()
            .filter { (it.from.id as? ProjectComponentIdentifier)?.projectPath in projetsMoteur }
            .mapNotNull { it.requested as? ModuleComponentSelector }
            .filter { it.group == groupeAtelier }
            .map { dependencies.create("${it.group}:${it.module}:${it.version}") }.distinct()
        val moteur = configurations.detachedConfiguration(*racines.toTypedArray())
        fun <T : Any> recopier(attribut: Attribute<T>) {
            moteur.attributes.attribute(attribut, runtime.attributes.getAttribute(attribut)!!)
        }
        runtime.attributes.keySet().forEach { recopier(it) }
        val publiees = modules(moteur)
        val inventaire = if (providers.gradleProperty("inventaireMoteur").isPresent) {
            publiees.filterNot { it.group == groupeAtelier }
        } else {
            modules(runtime) - publiees
        }
        file(providers.gradleProperty("inventaireBibliotheques").get()).writeText(
            inventaire.map { "${it.group}:${it.module}:${it.version}=releaseRuntimeClasspath\n" }
                .sorted().joinToString("")
        )
    }
}
