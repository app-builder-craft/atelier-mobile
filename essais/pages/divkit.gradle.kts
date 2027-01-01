
val sdkRobolectric by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
}

dependencies {
    testImplementation(libs.junit)
    sdkRobolectric(libs.sdk.robolectric)
    testImplementation(libs.robolectric)
}

tasks.withType<Test>().configureEach {
    inputs.files(sdkRobolectric)
    systemProperty("robolectric.offline", "true")
    doFirst {
        systemProperty(
            "robolectric.dependency.dir",
            sdkRobolectric.singleFile.parentFile.absolutePath,
        )
    }
}
