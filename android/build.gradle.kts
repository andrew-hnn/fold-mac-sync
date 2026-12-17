// AGP 9 has built-in Kotlin: no org.jetbrains.kotlin.android plugin.
// Declaring the Compose compiler plugin here aligns the Kotlin Gradle plugin to its version.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
}
