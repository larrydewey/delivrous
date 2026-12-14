import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.dependencies

/** An Android library module. Kotlin comes built into AGP 9. */
class AndroidLibraryPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.library")
        extensions.configure(LibraryExtension::class.java) { configureAndroidLibrary(this) }
        configureKotlin()
        dependencies {
            add("testImplementation", libs.library("junit"))
        }
    }
}
