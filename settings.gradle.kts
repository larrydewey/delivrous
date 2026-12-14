pluginManagement {
    includeBuild("build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "delivrous"

include(
    ":app",
    ":core:model",
    ":core:data",
    ":sources:api",
    ":sources:gneist",
    ":sources:github",
    ":sources:forgejo",
    ":sources:gitlab",
    ":sources:fdroid",
    ":engine:select",
    ":engine:verify",
    ":engine:install",
    ":engine:work",
    ":auth",
)
