plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Agent: standalone on-device phone agent (docs/agent.md). Own applicationId, shared debug key.
val sharedDebugKeystore = rootProject.file("debug.keystore")

android {
    namespace = "io.github.andrewhnn.agent"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "io.github.andrewhnn.agent"
        minSdk = 33
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters += "arm64-v8a" }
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

    buildFeatures {
        compose = true
        aidl = true // IPhoneService: Agent and its Shizuku process
    }

    packaging {
        jniLibs {
            // The DSP opens Qualcomm's libraries as files, so they must be unpacked at install.
            useLegacyPackaging = true
            // Keep only the runtime for the Fold's NPU (Hexagon v75).
            excludes += setOf("**/libQnnHtpPrepare.so", "**/libQnnDsp*.so", "**/libQnnGpu.so",
                "**/libQnnHtpV68*.so", "**/libQnnHtpV69*.so", "**/libQnnHtpV73*.so", "**/libQnnHtpV79*.so", "**/libQnnHtpV81*.so", "**/libQnnHtpV85*.so", "**/libLiteRtCompilerPlugin_Qualcomm.so",
                // The wake words only need the Java half of sherpa-onnx.
                "**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
        }
    }
}

dependencies {
    implementation(project(":model-api"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom.agent))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    // Gemma 4 E4B through LiteRT-LM: the on-device model Agent shares with Recap.
    implementation(libs.litertlm.android)
    // NPU test build of Gemma: LiteRT's Qualcomm bridge and Qualcomm's runtime. The bridge must match LiteRT-LM's version.
    implementation(libs.litert.npu.qualcomm)
    implementation(libs.qnn.runtime)
    // Turns app buttons and dish names into English on the phone, to match them by meaning.
    implementation(libs.mlkit.translate)
    // Hears "Okay Agent". Its model is in assets/wake (sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01, Apache 2.0).
    implementation(libs.sherpa.onnx)
    // Reads and touches other apps' screens as the shell user.
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    // Reads the text in the user's screenshots. The model is in the app, about 4 MB.
    implementation(libs.mlkit.text)
    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}
