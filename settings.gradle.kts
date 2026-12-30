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
        // Shared runners can hit Maven Central rate limits on this 157 MiB test artifact.
        if (providers.environmentVariable("GITHUB_ACTIONS").orNull == "true") {
            maven("https://maven-central.storage-download.googleapis.com/maven2") {
                content { includeModule("org.robolectric", "nativeruntime-dist-compat") }
            }
        }
        mavenCentral()
    }
}

rootProject.name = "NiosMessV3"

include(":app")
include(":core:designsystem")
include(":core:crypto-rust")
include(":core:network")
include(":core:data")
