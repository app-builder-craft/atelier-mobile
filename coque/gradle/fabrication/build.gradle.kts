plugins {
    `java-gradle-plugin`
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(libs.serialization.json)
}

gradlePlugin {
    plugins {
        create("fabrication") {
            id = "atelier.fabrication-moteur"
            implementationClass = "atelier.fabrication.Fabrication"
        }
    }
}
