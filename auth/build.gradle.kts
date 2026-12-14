plugins {
    alias(libs.plugins.delivrous.android.library)
}

android {
    namespace = "dev.delivrous.auth"
}

dependencies {
    api(project(":sources:api"))
    implementation(libs.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)

    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
