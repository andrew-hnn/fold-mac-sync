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
    }
}

rootProject.name = "FoldSync"
include(":app")
include(":airplay", ":capture")
// Conversation recaps (docs/recap.md): :wear on the Galaxy Watch, :recap on the phone (same applicationId).
include(":wear", ":recap")
// Unlocking the Mac from the Galaxy Watch (docs/watch-unlock.md). Watch only, no phone part.
include(":unlock")
