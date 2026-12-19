pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Only the WebRTC voice-activity detector comes from JitPack.
        maven("https://jitpack.io") {
            content { includeGroup("com.github.gkonovalov.android-vad") }
        }
    }
}

rootProject.name = "FoldSync"
include(":app")
include(":airplay", ":capture")
// Conversation recaps (docs/recap.md): :wear on the Galaxy Watch, :recap on the phone (same applicationId).
include(":wear", ":recap", ":models")
