plugins { kotlin("jvm") version "2.4.21"; id("org.jetbrains.kotlin.plugin.compose") version "2.4.21"; id("org.jetbrains.compose") version "1.13.0"; application }
dependencies {
  implementation(compose.desktop.currentOs)
  implementation("org.jetbrains.compose.material3:material3:1.13.0")
}
kotlin { jvmToolchain(21) }
application { mainClass.set("PreviewKt") }
sourceSets.main { kotlin.srcDir("src"); kotlin.srcDir("../android/app/src/main/kotlin"); kotlin.include("Preview.kt","**/foldsync/ui/*.kt","**/pods/Aap.kt"); kotlin.exclude("**/MainActivity.kt","**/PodsCard.kt") }
