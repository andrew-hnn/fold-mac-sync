plugins { kotlin("jvm") version "2.4.21"; id("org.jetbrains.kotlin.plugin.compose") version "2.4.21"; id("org.jetbrains.compose") version "1.13.0"; application }
dependencies {
  implementation(compose.desktop.currentOs)
  implementation("org.jetbrains.compose.material3:material3:1.13.0")
  implementation("org.json:json:20260814")
}
kotlin { jvmToolchain(21) }
application { mainClass.set("PreviewKt") }
sourceSets.main { kotlin.srcDir("src"); kotlin.srcDir("../android/agent/src/main/kotlin"); kotlin.include("Preview.kt","Stub.kt","**/ui/*.kt","**/Entry.kt","**/chat/Turn.kt","**/task/Work.kt","**/watch/Watching.kt"); kotlin.exclude("**/ui/Font.kt") }
