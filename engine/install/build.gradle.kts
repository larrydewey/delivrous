plugins {
    alias(libs.plugins.delivrous.android.library)
}

android {
    namespace = "dev.delivrous.engine.install"
}

dependencies {
    api(project(":engine:select"))
    api(project(":engine:verify"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.apksig)
    testImplementation(testFixtures(project(":engine:verify")))
}
