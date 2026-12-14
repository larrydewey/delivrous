plugins {
    alias(libs.plugins.delivrous.android.library)
}

android {
    namespace = "dev.delivrous.engine.work"
}

dependencies {
    api(project(":sources:api"))
    api(project(":engine:install"))
    implementation(project(":core:data"))
    implementation(libs.work.runtime)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.work.testing)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(testFixtures(project(":engine:verify")))
}
