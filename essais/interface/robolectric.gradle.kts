
android.testOptions.unitTests.isIncludeAndroidResources = true

val androidRobolectric = configurations.create("androidRobolectric") {
    isCanBeConsumed = false
    isTransitive = false
}

dependencies {
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    // Android 17 a retiré InputManager.getInstance(), appelé par l’Espresso transitif.
    testRuntimeOnly(libs.espresso.core)
    // Android 37, comme la coque. Version attendue par Robolectric 4.18.1.
    androidRobolectric("org.robolectric:android-all-instrumented:17-robolectric-16653203-i7")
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
