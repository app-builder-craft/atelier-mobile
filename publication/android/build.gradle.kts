plugins {
    alias(libs.plugins.android.library)
    `maven-publish`
}

android {
    namespace = "atelier.mobile.android"
    compileSdk {
        version = release(libs.versions.compileSdk.get().toInt()) {
            minorApiLevel = libs.versions.compileSdkMinor.get().toInt()
        }
    }
    buildToolsVersion = libs.versions.buildTools.get()
    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    publishing {
        singleVariant("release") { withSourcesJar() }
    }
}

dependencies {
    api(project(":socle"))
    implementation(libs.ktor.okhttp)
    implementation(libs.lifecycle.process)
}

publishing {
    publications {
        register<MavenPublication>("bibliotheque") {
            afterEvaluate { from(components["release"]) }
        }
    }
}
