plugins {
    `java-library`
    `maven-publish`
}

dependencies {
    compileOnly(libs.lint.api)
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 17
}

tasks.jar {
    manifest.attributes["Lint-Registry-v2"] = "atelier.lint.Registre"
}

java {
    withSourcesJar()
}

publishing {
    publications {
        create<MavenPublication>("bibliotheque") {
            from(components["java"])
        }
    }
}
