plugins {
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

subprojects {
    group = "io.github.app-builder-craft"
    version = providers.gradleProperty("atelierVersion").get()
    pluginManager.withPlugin("maven-publish") {
        extensions.configure<PublishingExtension> {
            repositories {
                maven {
                    name = "pieces"
                    url = uri(
                        providers.gradleProperty("atelierPieces").orNull
                            ?: rootProject.layout.buildDirectory.dir("pieces").get().asFile.path
                    )
                }
            }
        }
    }
}

val ktlint = configurations.create("ktlint") {
    isCanBeConsumed = false
    attributes {
        attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.SHADOWED))
    }
}
dependencies { ktlint(libs.ktlint) }

tasks.register<JavaExec>("verifierFormat") {
    classpath = ktlint
    mainClass.set("com.pinterest.ktlint.Main")
    workingDir(rootDir.parentFile)
    args("{publication,coque}/**/*.{kt,kts}", "!**/.gradle/**", "!**/build/**")
}
