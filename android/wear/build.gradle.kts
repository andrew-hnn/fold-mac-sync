plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Same shared debug key and applicationId as :recap (the phone app). The Wearable Data Layer only connects a watch app and a phone app that
// have the same applicationId and the same signing certificate.
val sharedDebugKeystore = rootProject.file("debug.keystore")

android {
    namespace = "io.github.andrewhnn.foldsync.wear"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.andrewhnn.recap"
        minSdk = 33 // Wear OS 4+; the Galaxy Watch8 runs Wear OS 7 (Android 17, API 37)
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

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.play.services.wearable)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.wear.compose.material3)
    implementation(libs.androidx.wear.compose.foundation)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(libs.webrtc.vad)
}
