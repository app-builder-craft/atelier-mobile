plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "atelier.mobile.pages"
    compileSdk {
        version = release(libs.versions.compileSdk.get().toInt()) {
            minorApiLevel = libs.versions.compileSdkMinor.get().toInt()
        }
    }
    buildToolsVersion = libs.versions.buildTools.get()
    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
    }
    buildFeatures {
        compose = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

val divkit = findProject(":pages-divkit")
androidComponents.onVariants { variante ->
    val source = if (divkit == null) "src/a2uiSeul/kotlin" else "src/avecDivkit/kotlin"
    variante.sources.kotlin?.addStaticSourceDirectory(source)
}

dependencies {
    implementation(project(":moteur"))
    api(project(":pages-communes"))
    divkit?.let { implementation(it) }
    implementation(platform(libs.compose.bom))
    implementation(libs.a2ui.engine)
    implementation(libs.serialization.json)
    implementation(libs.compose.material3.a2ui)
    implementation(libs.compose.material3.pages)
    testImplementation(libs.junit)
}

val sdkRobolectric by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
}

dependencies {
    sdkRobolectric(libs.sdk.robolectric)
    testImplementation(libs.robolectric)
}

tasks.withType<Test>().configureEach {
    inputs.files(sdkRobolectric)
    systemProperty("robolectric.offline", "true")
    doFirst {
        systemProperty(
            "robolectric.dependency.dir",
            sdkRobolectric.singleFile.parentFile.absolutePath
        )
    }
}
