// Tracemark: a tracing-style logging library for Kotlin Multiplatform.
// The library is :tracemark. :tracemark-otlp sends records over the network
// and is kept apart so apps that must not hold networking code never pull it in.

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

rootProject.name = "tracemark-root"

include(":tracemark", ":tracemark-otlp", ":tracemark-server", ":samples:demo")
