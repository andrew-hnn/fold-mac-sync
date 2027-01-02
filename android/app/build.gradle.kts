plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    // AppFunctions compiler (assistant/FoldSyncFunctions.kt).
    alias(libs.plugins.ksp)
}

// CI decodes the DEBUG_KEYSTORE_B64 secret to android/debug.keystore so every debug APK has the
// same signature and installs over the previous one. Without it, AGP's default debug key is used.
val sharedDebugKeystore = rootProject.file("debug.keystore")

android {
    namespace = "io.github.andrewhnn.foldsync"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "io.github.andrewhnn.foldsync"
        minSdk = 31
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    signingConfigs {
        getByName("debug") {
            if (sharedDebugKeystore.exists()) {
                storeFile = sharedDebugKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        debug {
            // This is the build that runs on the phone every day. Android runs a debuggable app much slower, Compose most of
            // all. For a debugger or run-as, set it back to true.
            isDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            // R8 with shrinking, optimisation and renaming off (see proguard-rules.pro): it only strips the
            // debug information. Signed with the shared key so it installs over a debug build.
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    // Android's Log does nothing in unit tests, instead of throwing.
    testOptions { unitTests.isReturnDefaultValues = true }
    // Android's build plugin adds this check, meant for the Play Store, to every build that isn't debuggable.
    lint { checkReleaseBuilds = false }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
        // IClipService / IClipCallback: app <-> Shizuku UserService (runs as shell, uid 2000).
        aidl = true
    }
}

dependencies {
    implementation(project(":airplay"))
    implementation(project(":capture"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom.agent))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    // Where the phone folds (ui/BridgeScreen.kt).
    implementation(libs.androidx.window)
    // Bridge on the watch (watch/WatchLink.kt).
    implementation(libs.play.services.wearable)
    implementation(libs.kotlinx.coroutines.play.services)
    // Material 3 XML parent (Theme.Material3.DayNight) for the app window theme / splash background.
    implementation(libs.material)
    implementation(libs.play.services.code.scanner)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(libs.hiddenapibypass)
    // Actions for Gemini and other assistants (assistant/FoldSyncFunctions.kt).
    implementation(libs.androidx.appfunctions)
    ksp(libs.androidx.appfunctions.compiler)

    testImplementation(libs.junit)
    // Real org.json for JVM tests (android.jar only has stubs that throw).
    testImplementation(libs.org.json)
}
