
android.testOptions.unitTests.isIncludeAndroidResources = true

val androidRobolectric = configurations.create("androidRobolectric") {
    isCanBeConsumed = false
    isTransitive = false
}

dependencies {
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    // Android 36 pour Robolectric 4.16.1. Gradle fournit le JAR au banc JVM.
    androidRobolectric("org.robolectric:android-all-instrumented:16-robolectric-13921718-i7")
}

val sdkRobolectric = tasks.register<Sync>("preparerSdkRobolectric") {
    from(androidRobolectric)
    into(layout.buildDirectory.dir("robolectric"))
}

tasks.withType<Test>().configureEach {
    dependsOn(sdkRobolectric)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", sdkRobolectric.get().destinationDir)
}
