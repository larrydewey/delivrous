plugins {
    `kotlin-dsl`
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    compileOnly(libs.android.gradle.plugin)
    compileOnly(libs.kotlin.gradle.plugin)
    compileOnly(libs.compose.compiler.gradle.plugin)
}

gradlePlugin {
    plugins {
        register("jvmLibrary") {
            id = "delivrous.jvm.library"
            implementationClass = "JvmLibraryPlugin"
        }
        register("androidLibrary") {
            id = "delivrous.android.library"
            implementationClass = "AndroidLibraryPlugin"
        }
        register("androidApplication") {
            id = "delivrous.android.application"
            implementationClass = "AndroidApplicationPlugin"
        }
        register("androidCompose") {
            id = "delivrous.android.compose"
            implementationClass = "AndroidComposePlugin"
        }
    }
}
