plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Recap: the phone side of the Galaxy Watch conversation recaps (docs/recap.md). Same applicationId and
// signing key as :wear, which the Wearable Data Layer requires.
val sharedDebugKeystore = rootProject.file("debug.keystore")

android {
    namespace = "io.github.andrewhnn.recap"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "io.github.andrewhnn.recap"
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

    packaging {
        resources {
            // Duplicate metadata from the Anthropic SDK's Jackson/OkHttp/Kotlin dependencies.
            excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/DEPENDENCIES", "META-INF/INDEX.LIST")
        }
    }
}

dependencies {
    implementation(project(":models"))
    testImplementation("junit:junit:4.13.2")
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom.recap))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.icons.extended)
    implementation(libs.play.services.wearable)
    implementation(libs.anthropic.java)
    // On-device Gemini Nano (AICore) for summaries and ML Kit speech recognition for transcripts.
    implementation(libs.mlkit.genai.prompt)
    implementation(libs.mlkit.genai.speech)
    // Gemma 4 E2B (audio in) through LiteRT-LM, for phones without Nano.
    implementation(libs.litertlm.android)
}
