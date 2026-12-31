import atelier.fabrication.Produire

plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    id("atelier.fabrication-moteur")
}

val pagesA2ui = providers.gradleProperty("pagesA2ui")
tasks.named<Produire>("fabriquerMoteur") {
    pages.set(pagesA2ui)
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

dependencies {
    api(libs.coroutines)
    api(libs.datetime)

    if (avecContrats) {
        implementation(libs.ktor.core)
        implementation(libs.serialization.json)
    }
    testImplementation(libs.junit)
}
