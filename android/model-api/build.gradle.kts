plugins {
    alias(libs.plugins.android.library)
}

// Shared AIDL for the Agent-hosted model service (Gemma, Whisper). Apps that call the service depend on this.
android {
    namespace = "io.github.andrewhnn.agent.model"
    compileSdk = 37
    defaultConfig { minSdk = 33 }
    buildFeatures { aidl = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
