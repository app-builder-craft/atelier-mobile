plugins {
    `java-library`
}

group = "atelier"

dependencies {
    compileOnly(libs.lint.api)
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 17
}

tasks.jar {
    manifest.attributes["Lint-Registry-v2"] = "atelier.lint.Registre"
}
