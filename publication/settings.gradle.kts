pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
    versionCatalogs {
        create("libs") {
            from(files("../coque/gradle/libs.versions.toml"))
        }
    }
}

rootProject.name = "atelier-mobile"
include(":socle", ":android", ":pages-a2ui", ":pages-divkit", ":fabrication", ":regles-lint")
project(":pages-a2ui").projectDir = file("pages/a2ui")
project(":pages-divkit").projectDir = file("pages/divkit")
listOf(":pages-a2ui", ":pages-divkit").forEach {
    project(it).buildFileName = "../bibliotheque.gradle.kts"
}
