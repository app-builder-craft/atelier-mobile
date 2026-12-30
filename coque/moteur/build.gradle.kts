plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
    id("atelier.fabrication-moteur")
}

val avecContrats =
    file("contrat.json").isFile || fileTree("contrats") { include("*.json") }.files.isNotEmpty()

kotlin {
    jvmToolchain(21)
    sourceSets.main {
        kotlin.srcDir(tasks.named("fabriquerMoteur"))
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
