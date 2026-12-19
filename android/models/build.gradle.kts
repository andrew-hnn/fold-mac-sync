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

    // Optional direct QNN C API runner. The QNN headers are Qualcomm SDK files that are not in this repository:
    // build with -PqnnInclude=<QAIRT>/include/QNN to include libqnnwhisper.so; otherwise Recap uses ONNX Runtime.
    val qnnInclude = providers.gradleProperty("qnnInclude").orNull
    if (qnnInclude != null) {
        defaultConfig {
            externalNativeBuild { cmake { arguments += "-DQNN_INCLUDE=$qnnInclude"; abiFilters += "arm64-v8a" } }
        }
        externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }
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
