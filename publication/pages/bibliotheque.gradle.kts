plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
    `maven-publish`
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
    publishing {
        singleVariant("release") { withSourcesJar() }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

val divkit = project.name == "pages-divkit"
val a2ui = rootProject.file("pages/a2ui")
androidComponents.onVariants { variante ->
    val lecteur = if (divkit) "avecDivkit" else "a2uiSeul"
    variante.sources.kotlin?.addStaticSourceDirectory(a2ui.resolve("src/$lecteur/kotlin").path)
    variante.sources.kotlin?.addStaticSourceDirectory(
        rootProject.file("pages/communes/src/main/kotlin").path
    )
    if (divkit) {
        variante.sources.kotlin?.addStaticSourceDirectory(a2ui.resolve("src/main/kotlin").path)
    }
}

dependencies {
    implementation(project(":socle"))
    implementation(platform(libs.compose.bom))
    implementation(libs.a2ui.engine)
    implementation(libs.serialization.json)
    implementation(libs.compose.material3.a2ui)
    implementation(libs.compose.material3.pages)
    implementation(libs.lifecycle.viewmodel)
    implementation(libs.lifecycle.runtime.compose)
    if (divkit) {
        implementation(libs.divkit.compose)
        implementation(libs.coil.core)
    }
    testImplementation(libs.junit)
}

publishing {
    publications {
        register<MavenPublication>("bibliotheque") {
            afterEvaluate { from(components["release"]) }
        }
    }
}

val sdkRobolectric by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
}

dependencies {
    sdkRobolectric(libs.sdk.robolectric)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.activity.compose)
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
