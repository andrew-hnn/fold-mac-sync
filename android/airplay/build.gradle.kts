plugins { alias(libs.plugins.android.library) }

android {
    namespace = "com.henry.kite.airplay"
    compileSdk = 37
    defaultConfig { minSdk = 29 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.bouncycastle.provider)
    implementation(libs.jmdns)
}
