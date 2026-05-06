pluginManagement {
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

rootProject.name = "Kitty"

include(
    ":app",
    ":core:accessibility",
    ":core:agent",
    ":core:analytics",
    ":core:common",
    ":core:data",
    ":core:model",
    ":core:network",
    ":core:overlay",
    ":core:virtualdisplay",
    ":core:voice",
)
