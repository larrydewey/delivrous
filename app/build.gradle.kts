import java.util.Properties

plugins {
    alias(libs.plugins.delivrous.android.application)
    alias(libs.plugins.delivrous.android.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Release signing comes from CI secrets via environment variables, or from an
// untracked keystore.properties for a local release build. Never from the repo.
val signing: Map<String, String?> = run {
    val local = Properties().apply {
        val f = rootProject.file("keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    fun pick(env: String, prop: String) = System.getenv(env) ?: local.getProperty(prop)
    mapOf(
        "storeFile" to pick("RELEASE_KEYSTORE_PATH", "storeFile"),
        "storePassword" to pick("RELEASE_KEYSTORE_PASSWORD", "storePassword"),
        "keyAlias" to pick("RELEASE_KEY_ALIAS", "keyAlias"),
        "keyPassword" to pick("RELEASE_KEY_PASSWORD", "keyPassword"),
    )
}
val hasReleaseSigning = signing.values.all { !it.isNullOrBlank() }

android {
    namespace = "dev.delivrous.app"

    defaultConfig {
        applicationId = "dev.delivrous.app"
        versionCode = (findProperty("delivrous.versionCode") as String?)?.toInt() ?: 1
        versionName = (findProperty("delivrous.versionName") as String?) ?: "0.1.0-dev"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(signing.getValue("storeFile")!!)
                storePassword = signing["storePassword"]
                keyAlias = signing["keyAlias"]
                keyPassword = signing["keyPassword"]
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    dependenciesInfo {
        // No Google-encrypted dependency blob in the APK: it only serves Play.
        includeInApk = false
        includeInBundle = false
    }
}

dependencies {
    implementation(project(":core:data"))
    implementation(project(":sources:api"))
    implementation(project(":engine:install"))
    implementation(project(":engine:work"))
    implementation(project(":auth"))
    implementation(project(":sources:gneist"))
    implementation(project(":sources:github"))
    implementation(project(":sources:forgejo"))
    implementation(project(":sources:gitlab"))
    implementation(project(":sources:fdroid"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)
    implementation(libs.zxing.core)

    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.datastore.preferences)
    debugImplementation(libs.compose.ui.test.manifest)
}
