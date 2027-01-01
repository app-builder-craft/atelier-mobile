import atelier.fabrication.Produire
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    id("atelier.fabrication-moteur")
}

val pagesA2ui = providers.gradleProperty("pagesA2ui")
tasks.named<Produire>("fabriquerMoteur") {
    pages.set(pagesA2ui)
    divkit.set(findProject(":pages-divkit") != null)
}

val avecContrats =
    fileTree("contrats") { include("*.json") }.files.isNotEmpty()

kotlin {
    jvmToolchain(21)
    sourceSets.main {
        kotlin.srcDir(tasks.named<Produire>("fabriquerMoteur").flatMap { it.sortie })
        if (pagesA2ui.isPresent) {
            kotlin.srcDir("src/pages/kotlin")
        }
        if (avecContrats) {
            kotlin.srcDir("src/service/kotlin")
        }
    }
}

// Android 11 n’a pas les fonctions récentes de Java. Lint ne les voit pas dans ce module.
// Les essais, eux, tournent sur le poste avec tout le JDK.
tasks.compileJava {
    options.release = 11
}
tasks.compileKotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_11
        freeCompilerArgs.add("-Xjdk-release=11")
    }
}

dependencies {
    api(libs.coroutines)
    api(libs.datetime)

    if (avecContrats) {
        implementation(libs.ktor.core)
        implementation(libs.serialization.json)
    }
    testImplementation(libs.junit)
}
