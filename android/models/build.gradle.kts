plugins {
    alias(libs.plugins.android.library)
}

// On-device models shared by Recap (and later the Agent app): a plain library, no service.
// Speech: Whisper via ONNX Runtime (CPU now, QNN/HTP when compiled assets and the QNN runtime libraries are provided).
android {
    namespace = "io.github.andrewhnn.models"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        minSdk = 33
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(libs.onnxruntime.android.qnn)
    api(libs.qnn.runtime)
    implementation(libs.kotlinx.coroutines.android)
}
