plugins {
    alias(libs.plugins.delivrous.android.library)
}

android {
    namespace = "dev.delivrous.auth"
}

dependencies {
    implementation(libs.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
}
