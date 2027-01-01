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
if (providers.gradleProperty("pagesA2ui").isPresent) {
    include(":pages-a2ui", ":pages-communes")
}
if (providers.gradleProperty("pagesDivkit").orNull == "true") {
    require(providers.gradleProperty("pagesA2ui").isPresent) { "pagesDivkit exige pagesA2ui" }
    include(":pages-divkit")
}
includeBuild("gradle/regles-lint")
includeBuild("gradle/fabrication")
