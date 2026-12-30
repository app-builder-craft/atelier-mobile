import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.ScopedArtifacts

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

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
    implementation(project(":moteur"))
    implementation(platform(libs.compose.bom))
    implementation(libs.activity.compose)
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
val signatures = layout.projectDirectory.file("frontiere.signatures")
val fichiersDePolitique = fileTree("src") {
    include("**/res/xml*/securite_reseau.xml", "**/res/xml*/exclusions_sauvegarde.xml")
}

androidComponents.onVariants { variante ->
    val compilation = variante.compileConfiguration
    compilation.resolutionStrategy.activateDependencyLocking()
    compilation.incoming.beforeResolve {
        val dependances = compilation.allDependencies
        require(dependances.none { it is FileCollectionDependency }) {
            "Frontière : les bibliothèques locales sont interdites dans l’interface."
        }
        val projets = dependances.filterIsInstance<ProjectDependency>()
        require(projets.all { it.path == ":moteur" }) {
            "Frontière : l’interface ne dépend que du module :moteur."
        }
    }

    val suffixe = variante.name.replaceFirstChar { it.uppercaseChar() }
    val manifeste = variante.artifacts.get(SingleArtifact.MERGED_MANIFEST)
    tasks.withType<Test>().matching { it.name == "test${suffixe}UnitTest" }.configureEach {
        inputs.file(manifeste)
        inputs.files(fichiersDePolitique)
        systemProperty("manifeste", manifeste.get().asFile)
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
    val controle = tasks.register<JavaExec>("verifierFrontiere$suffixe") {
        classpath = forbiddenApis
        mainClass = "de.thetaphi.forbiddenapis.cli.CliMain"
        inputs.file(signatures)
        inputs.file(archive)
        inputs.files(plateforme, bibliotheques).withPropertyName("classpathAndroid")
        argumentProviders.add(
            CommandLineArgumentProvider {
                listOf(
                    "--signaturesfile",
                    signatures.asFile.path,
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
