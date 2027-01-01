import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    `java-gradle-plugin`
    `maven-publish`
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        languageVersion = KotlinVersion.KOTLIN_2_3
        apiVersion = KotlinVersion.KOTLIN_2_3
    }
}

java {
    withSourcesJar()
}

dependencies {
    compileOnly("com.android.tools.build:gradle-api:${libs.versions.agp.get()}") {
        isTransitive = false
    }
    compileOnly("com.android.tools.build:gradle-common-api:${libs.versions.agp.get()}") {
        isTransitive = false
    }
    implementation(libs.serialization.json)
    implementation("org.ow2.asm:asm:9.11.1")
}

gradlePlugin {
    plugins {
        create("fabrication") {
            id = "io.github.app-builder-craft.fabrication"
            implementationClass = "atelier.fabrication.Fabrication"
        }
    }
}

apply(plugin = "ivy-publish")

publishing {
    publications {
        create<IvyPublication>("marqueur") {
            organisation = "io.github.app-builder-craft.fabrication"
            module = "$organisation.gradle.plugin"
            revision = project.version.toString()
            descriptor.withXml {
                val racine = asNode()
                val configurations = (
                    racine.get(
                        "configurations"
                    ) as List<*>
                    ).single() as groovy.util.Node
                configurations.appendNode(
                    "conf",
                    mapOf(
                        "name" to "default",
                        "visibility" to "public"
                    )
                )
                val dependances = (
                    racine.get(
                        "dependencies"
                    ) as List<*>
                    ).single() as groovy.util.Node
                dependances.appendNode(
                    "dependency",
                    mapOf(
                        "org" to project.group,
                        "name" to project.name,
                        "rev" to project.version,
                        "conf" to "default->default"
                    )
                )
            }
        }
    }
}
