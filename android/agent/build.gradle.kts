plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Agent: standalone on-device phone agent (docs/agent.md). Own applicationId, shared debug key.
val sharedDebugKeystore = rootProject.file("debug.keystore")

android {
    namespace = "io.github.andrewhnn.agent"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.andrewhnn.agent"
        minSdk = 33 // EXTRA_AUDIO_SOURCE for the on-device recogniser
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
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    // On-device Gemini Nano (AICore, Prompt API) and ML Kit speech recognition.
    implementation(libs.mlkit.genai.prompt)
    implementation(libs.mlkit.genai.speech)
    // Gemma 4 E2B through LiteRT-LM: the background/offline fallback.
    implementation(libs.litertlm.android)
}
