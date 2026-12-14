plugins {
    alias(libs.plugins.delivrous.jvm.library)
    `java-test-fixtures`
}

dependencies {
    api(project(":core:model"))
    implementation(libs.apksig)
    // Test fixtures build and sign real APKs with throwaway keys.
    testFixturesApi(libs.apksig)
    testFixturesApi(project(":core:model"))
}
