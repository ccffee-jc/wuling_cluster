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

rootProject.name = "WulingClusterHub"
include(":cluster-sdk")
include(":core-protocol")
include(":core-theme")
include(":theme-visual-nav-fullbleed")
include(":feature-dji-navmap")
include(":core-renderer")
include(":app")
include(":demo-client")
include(":demo-static-card")
