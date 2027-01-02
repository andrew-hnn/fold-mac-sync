import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.*
import io.github.andrewhnn.foldsync.pods.NoiseMode
import io.github.andrewhnn.foldsync.ui.*
import java.io.File
import org.jetbrains.skia.EncodedImageFormat

fun c(v: Long) = Color(0xFF000000 or v)
val blue = lightColorScheme(primary=c(0x415F91),onPrimary=Color.White,secondaryContainer=c(0xDAE2F9),onSecondaryContainer=c(0x3E4759),tertiary=c(0x705575),onTertiary=Color.White,surface=c(0xF9F9FF),onSurface=c(0x191C20),onSurfaceVariant=c(0x44474E),outlineVariant=c(0xC4C6D0),surfaceBright=c(0xF9F9FF),surfaceContainer=c(0xEDEDF4),surfaceContainerHigh=c(0xE7E8EE),surfaceContainerHighest=c(0xE2E2E9),outline=c(0x74777F))
val night = darkColorScheme(primary=c(0xFFB68E),onPrimary=c(0x542200),secondaryContainer=c(0x5B4130),onSecondaryContainer=c(0xFFDCC7),tertiary=c(0xCACA93),onTertiary=c(0x323208),surface=c(0x19120D),onSurface=c(0xF0DFD6),onSurfaceVariant=c(0xD7C2B7),outlineVariant=c(0x52443B),surfaceBright=c(0x413731),surfaceContainer=c(0x261E18),surfaceContainerHigh=c(0x312822),surfaceContainerHighest=c(0x3C332D),outline=c(0x9F8D83))
val on = java.lang.reflect.Proxy.newProxyInstance(BridgeActions::class.java.classLoader, arrayOf(BridgeActions::class.java)) { me, m, a -> if (m.name == "equals") me === a[0] else if (m.name == "hashCode") 7 else null } as BridgeActions
val full = Bridge(
  Watch(Watch.Link.READY, "Galaxy Watch8", 76, false, true, true, false, true),
  Headphones(true, true, Headphones.Pods("AirPods Max", "Noise cancellation", true, 62, false, true, NoiseMode.CANCELLATION), listOf(Headphones.Other("Sony WF-1000XM5", 40))),
  Device(true, "MacBook Air", "Connected", Tone.GOOD, "Clipboard to Mac (42 chars)", "Safari", false, null, null, Line("Both ways, by itself", Tone.GOOD), Line("Shown on the Mac", Tone.GOOD), Line("Shown on the Mac", Tone.GOOD)),
  Config(true, true, true, Config.Shizuku("Sends what you copy to the Mac, but no passwords marked sensitive", Tone.GOOD, true, true), true, false, listOf("call log"),
    listOf(Config.Notice("a", "Sync status", "Always there while Bridge syncs", false), Config.Notice("b", "AirPods", "Noise control, while they are connected", false), Config.Notice("c", "AirPlay", "What is cast, with Stop", true), Config.Notice("d", "Continue from Mac", "When the Mac has something open", true)),
    true, listOf(Config.App("1", "Messenger", true), Config.App("2", "Zalo", true), Config.App("3", "Gmail", false)), listOf("Arrow", "Dot", "Ring"), 0, true, true),
)
val bare = Bridge(Watch(Watch.Link.NO_BRIDGE, "Galaxy Watch8"), Headphones(), Device(), Config(bluetooth = false, shizuku = Config.Shizuku("Shizuku isn't running", Tone.WAITING), notices = listOf(Config.Notice("a", "Sync status", "Always there while Bridge syncs", true, true)), callsMissing = listOf("phone state", "contacts")))
val flat = Fold(true, 425.dp, 425.dp); val table = Fold(false, 425.dp, 425.dp, true)
@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3ExpressiveApi::class)
fun shot(name: String, tab: Tab, w: Int, h: Int, state: Bridge = full, dark: Boolean = false, fold: Fold? = null, big: Float = 1f, d: Float = 1.2f) = try {
  val s = ImageComposeScene((w*d).toInt(), (h*d).toInt(), Density(d, big)) { MaterialExpressiveTheme(if (dark) night else blue, MotionScheme.expressive()) { BridgeScreen(state, on, tab, {}, fold) } }
  var t = 0; while (t < 1600) { s.render(t * 1_000_000L); t += 16; Thread.sleep(1) }
  File("/tmp/shots/$name.jpg").writeBytes(s.render(1_600_000_000L).encodeToData(EncodedImageFormat.JPEG, 82)!!.bytes); s.close()
} catch (e: Throwable) { println("FAILED $name"); e.printStackTrace() }
fun main() {
  File("/tmp/shots").mkdirs()
  for (t in Tab.entries) { shot("cover-${t.name}", t, 409, 919, dark = t == Tab.HEADPHONES); shot("inner-${t.name}", t, 851, 882, fold = flat, dark = t == Tab.DEVICE); shot("bare-${t.name}", t, 409, 919, bare) }
  shot("table", Tab.HEADPHONES, 882, 851, fold = table)
  shot("big", Tab.HEADPHONES, 409, 919, big = 1.5f)
  shot("bigheadinner", Tab.HEADPHONES, 851, 882, big = 1.5f, fold = flat); shot("biginner", Tab.CONFIG, 851, 882, big = 1.5f, fold = flat)
  println("ok")
}
