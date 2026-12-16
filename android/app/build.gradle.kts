plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// CI decodes the DEBUG_KEYSTORE_B64 secret to android/debug.keystore so every debug APK has the
// same signature and installs over the previous one. Without it, AGP's default debug key is used.
val sharedDebugKeystore = rootProject.file("debug.keystore")

android {
    namespace = "io.github.andrewhnn.foldsync"
    compileSdk = 37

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

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            // Duplicate metadata from the Anthropic SDK's Jackson/OkHttp/Kotlin dependencies.
            excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/DEPENDENCIES", "META-INF/INDEX.LIST")
        }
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
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    // Material 3 XML parent (Theme.Material3.DayNight) for the app window theme / splash background.
    implementation(libs.material)
    implementation(libs.play.services.code.scanner)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    // Conversation recaps: watch audio over the Data Layer, summaries from Claude.
    implementation(libs.play.services.wearable)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.anthropic.java)

    testImplementation(libs.junit)
    // Real org.json for JVM tests (android.jar only has stubs that throw).
    testImplementation(libs.org.json)
}
