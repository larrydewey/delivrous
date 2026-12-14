import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.LibraryExtension
import com.android.build.api.dsl.Lint
import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinBaseExtension
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

internal val Project.libs: VersionCatalog
    get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

internal fun VersionCatalog.version(name: String): String =
    findVersion(name).get().requiredVersion

internal fun VersionCatalog.library(name: String) = findLibrary(name).get()

/** Bytecode level for every module: what D8 and the JVM tests both run. */
internal val JAVA_LEVEL = JavaVersion.VERSION_17

/** Kotlin settings shared by JVM and Android modules. */
internal fun Project.configureKotlin() {
    extensions.configure(KotlinBaseExtension::class.java) {
        jvmToolchain(21)
    }
    tasks.withType<KotlinJvmCompile>().configureEach {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
            allWarningsAsErrors.set(true)
            freeCompilerArgs.add("-Xconsistent-data-class-copy-visibility")
        }
    }
    tasks.withType<Test>().configureEach {
        testLogging {
            events("failed")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }
}

/** Lint settings shared by Android modules: warnings fail the build. */
internal fun Lint.configureLint() {
    warningsAsErrors = true
    abortOnError = true
    checkReleaseBuilds = true
    // Version-freshness checks depend on the day the build runs, not the change.
    disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi")
}

internal fun Project.configureAndroidLibrary(ext: LibraryExtension) {
    ext.compileSdk {
        version = release(libs.version("compileSdk").toInt()) { minorApiLevel = libs.version("compileSdkMinor").toInt() }
    }
    ext.defaultConfig.minSdk = libs.version("minSdk").toInt()
    ext.compileOptions.sourceCompatibility = JAVA_LEVEL
    ext.compileOptions.targetCompatibility = JAVA_LEVEL
    ext.testOptions.unitTests.isIncludeAndroidResources = true
    ext.lint.configureLint()
}

internal fun Project.configureAndroidApplication(ext: ApplicationExtension) {
    ext.compileSdk {
        version = release(libs.version("compileSdk").toInt()) { minorApiLevel = libs.version("compileSdkMinor").toInt() }
    }
    ext.defaultConfig.minSdk = libs.version("minSdk").toInt()
    ext.defaultConfig.targetSdk = libs.version("targetSdk").toInt()
    ext.compileOptions.sourceCompatibility = JAVA_LEVEL
    ext.compileOptions.targetCompatibility = JAVA_LEVEL
    ext.testOptions.unitTests.isIncludeAndroidResources = true
    ext.lint.configureLint()
}
