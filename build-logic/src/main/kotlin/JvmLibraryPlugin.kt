import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.kotlin.dsl.dependencies

/** A pure Kotlin/JVM module: no Android APIs, fast unit tests. */
class JvmLibraryPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("org.jetbrains.kotlin.jvm")
        extensions.configure(JavaPluginExtension::class.java) {
            sourceCompatibility = JAVA_LEVEL
            targetCompatibility = JAVA_LEVEL
        }
        configureKotlin()
        dependencies {
            add("testImplementation", libs.library("junit"))
        }
    }
}
