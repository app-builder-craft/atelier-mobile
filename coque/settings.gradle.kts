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
}

rootProject.name = "coque-mobile"
include(":interface", ":moteur-android", ":moteur")
includeBuild("gradle/regles-lint")
includeBuild("gradle/fabrication")
