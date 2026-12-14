plugins {
    alias(libs.plugins.delivrous.jvm.library)
}

dependencies {
    api(project(":core:model"))
}
