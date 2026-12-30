import com.android.build.api.dsl.ApplicationExtension

val catalogue = extensions.getByType<VersionCatalogsExtension>().named("libs")
fun bibliotheque(alias: String) = catalogue.findLibrary(alias).get()

configure<ApplicationExtension> {
    defaultConfig.testInstrumentationRunner = "atelier.mobile.essai.LanceurEssais"
    testOptions.unitTests.isIncludeAndroidResources = true
    sourceSets.maybeCreate("testDebug").apply {
        kotlin.directories += listOf("src/essais/kotlin", "src/essais-jvm/kotlin")
        resources.srcDir("src/essais-jvm/resources")
    }
    sourceSets.getByName(
        "androidTest"
    ).java.srcDirs("src/essais/kotlin", "src/essais-android/kotlin")
}

val sdkRobolectric = configurations.create("androidRobolectric") {
    isCanBeConsumed = false
    isTransitive = false
}

dependencies {
    add(sdkRobolectric.name, "org.robolectric:android-all-instrumented:16-robolectric-13921718-i7")
    listOf("testDebugImplementation", "androidTestImplementation").forEach { cible ->
        add(cible, platform(bibliotheque("compose-bom")))
        add(cible, bibliotheque("compose-ui-test-junit4"))
        add(cible, bibliotheque("androidx-test-core"))
        add(cible, bibliotheque("androidx-test-junit"))
        add(cible, bibliotheque("ktor-mock"))
        add(cible, bibliotheque("serialization-json"))
    }
    add("testDebugImplementation", bibliotheque("robolectric"))
    add("androidTestImplementation", bibliotheque("androidx-test-runner"))
    add("androidTestImplementation", bibliotheque("compose-ui-test-junit4-accessibility"))
}

val preparerSdk = tasks.register<Sync>("preparerSdkEssais") {
    from(sdkRobolectric)
    into(layout.buildDirectory.dir("robolectric"))
}

tasks.withType<Test>().matching { it.name == "testDebugUnitTest" }.configureEach {
    dependsOn(preparerSdk)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", preparerSdk.get().destinationDir)
}
