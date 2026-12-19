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

rootProject.name = "deg26"

if (file("../knot").exists()) {
    includeBuild("../knot")
}

include(":deg26-contracts")
include(":deg26-shared")
include(":deg26-server")
include(":androidApp")
