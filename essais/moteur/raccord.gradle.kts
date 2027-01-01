
val raccordPublie = configurations.create("raccordPublie") {
    isCanBeConsumed = false
    isTransitive = false
}
dependencies {
    add(raccordPublie.name, "io.github.app-builder-craft:android:${libs.versions.atelier.get()}@aar")
    testImplementation(libs.ktor.okhttp)
}
val extraireRaccord = tasks.register<Copy>("extraireRaccord") {
    from(raccordPublie.elements.map { zipTree(it.single().asFile) })
    include("classes.jar")
    into(layout.buildDirectory.dir("essais/raccord"))
}
val classesRaccord = files(extraireRaccord.map { it.destinationDir.resolve("classes.jar") })
amisPublies.from(classesRaccord)
dependencies { testImplementation(classesRaccord) }
