import com.android.build.api.variant.BuildConfigField
import java.net.URI

plugins {
    alias(libs.plugins.android.library)
}

val contrats = rootProject.fileTree("moteur/contrats") { include("*.json") }.files
val adressesLocales = providers.gradlePropertiesPrefixedBy("adresseLocale.").get()
    .mapKeys { (cle, _) -> cle.removePrefix("adresseLocale.") }
require(adressesLocales.keys.all { nom -> contrats.any { it.nameWithoutExtension == nom } }) {
    "adresseLocale : contrat inconnu"
}
val adresses = adressesLocales.map { (nom, adresse) ->
    val uri = URI(adresse)
    require(
        uri.scheme == "http" && uri.host == "127.0.0.1" &&
            uri.port in 1..65535 && uri.rawUserInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null &&
            uri.rawPath.matches(Regex("(/[A-Za-z0-9._~-]+)*/?")) &&
            uri.normalize().rawPath == uri.rawPath &&
            uri.rawPath.split('/').none { it in setOf(".", "..") }
    ) {
        "adresseLocale.$nom : HTTP local (127.0.0.1), port et chemin canonique"
    }
    "$nom=${uri.toASCIIString().trimEnd('/')}"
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
    buildFeatures {
        buildConfig = contrats.isNotEmpty()
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

androidComponents.onVariants { variante ->
    if (contrats.isNotEmpty()) {
        variante.sources.kotlin?.addStaticSourceDirectory("src/service/kotlin")
        variante.sources.manifests.addStaticManifestFile("src/service/AndroidManifest.xml")
        requireNotNull(variante.buildConfigFields).put(
            "PAGES_A2UI",
            BuildConfigField("boolean", (findProject(":pages-a2ui") != null).toString(), null)
        )
        val locales = if (variante.buildType == "debug") adresses.joinToString(" ") else ""
        requireNotNull(variante.buildConfigFields).put(
            "ADRESSES_LOCALES",
            BuildConfigField("String", "\"$locales\"", null)
        )
    }
}

dependencies {
    api(project(":moteur"))
    findProject(":pages-a2ui")?.let { api(it) }
    if (contrats.isNotEmpty()) {
        implementation(libs.ktor.okhttp)
        implementation(libs.lifecycle.process)
    }
}
