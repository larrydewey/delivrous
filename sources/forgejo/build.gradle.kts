plugins {
    alias(libs.plugins.delivrous.jvm.library)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    api(project(":sources:api"))
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
}
