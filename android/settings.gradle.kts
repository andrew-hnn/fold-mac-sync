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
        // Only for sherpa-onnx, whose own releases aren't on Maven Central.
        maven("https://jitpack.io") { content { includeGroup("com.github.k2-fsa.sherpa-onnx") } }
    }
}

rootProject.name = "FoldSync"
include(":app")
include(":airplay", ":capture")
// Conversation recaps (docs/recap.md): :wear on the Galaxy Watch, :recap on the phone (same applicationId).
include(":wear", ":recap")
// On-device phone agent (docs/agent.md): standalone app.
include(":agent", ":model-api")
// FoldSync on the Galaxy Watch: unlocking the Mac (docs/watch-unlock.md). Recap's watch app is :wear.
include(":watch")
// Shared AIDL for the Agent-hosted model service (Recap summarises through it).
include(":model-api")
