plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
    id("atelier.fabrication-moteur")
}

kotlin {
    jvmToolchain(21)
    sourceSets.main {
        kotlin.srcDir(tasks.named("fabriquerMoteur"))
        if (file("contrat.json").isFile) {
            kotlin.srcDir("src/service/kotlin")
        }
    }
}

dependencies {
    api(libs.coroutines)
    api(libs.datetime)

    if (file("contrat.json").isFile) {
        implementation(libs.ktor.core)
        implementation(libs.serialization.json)
    }
    testImplementation(libs.junit)
}
