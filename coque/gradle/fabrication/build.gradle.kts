plugins {
    `java-gradle-plugin`
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(libs.serialization.json)
    implementation("org.ow2.asm:asm:9.11.1")
}

gradlePlugin {
    plugins {
        create("fabrication") {
            id = "atelier.fabrication-moteur"
            implementationClass = "atelier.fabrication.Fabrication"
        }
    }
}
