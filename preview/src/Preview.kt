import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.*
import io.github.andrewhnn.agent.Entry
import io.github.andrewhnn.agent.chat.*
import io.github.andrewhnn.agent.task.*
import io.github.andrewhnn.agent.task.watch.Watching
import io.github.andrewhnn.agent.ui.*
import java.io.File
import java.time.*
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface

val D = "../android/agent/src/main/res/font/be_vietnam_"
val font = FontFamily(Font(File(D+"regular.ttf"), FontWeight.Normal), Font(File(D+"medium.ttf"), FontWeight.Medium), Font(File(D+"semibold.ttf"), FontWeight.SemiBold), Font(File(D+"bold.ttf"), FontWeight.Bold))
fun c(v: Long) = Color(0xFF000000 or v)
// A blue and an orange wallpaper, as Android would make them.
val blue = lightColorScheme(primary=c(0x415F91),onPrimary=Color.White,secondaryContainer=c(0xDAE2F9),onSecondaryContainer=c(0x3E4759),tertiary=c(0x705575),onTertiary=Color.White,surface=c(0xF9F9FF),onSurface=c(0x191C20),onSurfaceVariant=c(0x44474E),outlineVariant=c(0xC4C6D0),surfaceBright=c(0xF9F9FF),surfaceContainer=c(0xEDEDF4),surfaceContainerHigh=c(0xE7E8EE),surfaceContainerHighest=c(0xE2E2E9),outline=c(0x74777F))
val night = darkColorScheme(primary=c(0xFFB68E),onPrimary=c(0x542200),secondaryContainer=c(0x5B4130),onSecondaryContainer=c(0xFFDCC7),tertiary=c(0xCACA93),onTertiary=c(0x323208),surface=c(0x19120D),onSurface=c(0xF0DFD6),onSurfaceVariant=c(0xD7C2B7),outlineVariant=c(0x52443B),surfaceBright=c(0x413731),surfaceContainer=c(0x261E18),surfaceContainerHigh=c(0x312822),surfaceContainerHighest=c(0x3C332D),outline=c(0x9F8D83))
val today = LocalDate.of(2026,12,25)
fun at(d: Long, h: Int, m: Int) = today.minusDays(d).atTime(h,m).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
inline fun <reified T> none(): T = java.lang.reflect.Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { me, m, a -> if (m.name == "equals") me === a[0] else if (m.name == "hashCode") 7 else if (m.returnType == String::class.java) "" else null } as T
interface Both : HomeActions, ChatActions
val on = none<Both>()
val opts = listOf(Option("GrabBike Saver","15.000đ, 6 min"), Option("GrabBike","18.000đ, 3 min", true), Option("GrabBike Plus","26.000đ, 4 min"))
val steps = listOf("Opened Grab","Gemini is working in Grab","Searched for “Trường THPT”","Compared 3 rides")
val ride = "Tìm xe máy loại thường tới trường trên Grab, dưới 20.000đ"
val run = Work(ride, "Grab", Route.HIDDEN, steps.take(2), listOf("Set the destination", "Keep the pickup point", "Compare the rides", "Check price and wait", "Select the ride"), 3)
val ready = run.copy(at = 5, options = opts, outcome = Outcome.HandOff("Ready: GrabBike, 18,000₫, 3 min. Tap \"Book GrabBike\" yourself.", "Book GrabBike"), parked = true)
val question = run.copy(at = 1, outcome = Outcome.Question("I need you: Which school?"))
val ask = Work("tắt báo thức 7 giờ", "", Route.FUNCTION, listOf("Looking for a way"), ask = "Clock: updateAlarm\n{\"alarm\":\"07:00\",\"enabled\":false}")
fun turn(t: Long, w: Work, asked: String = w.goal) = Turn(t, asked, done = w.outcome != null, work = w)
val pho = Turn(at(0,12,4), "find a phở place open now", "Two places are open:\n\n- **Phở Hòa**, until 22:00\n- **Phở Lệ**, until 01:00\n\n[Phở Lệ](https://phole.vn/gio)", done = true)
val saver = turn(at(0,20,12), Work("turn on battery saver", outcome = Outcome.Answer("Battery saver is on")))
val offs = turn(at(0,20,13), Work("Turn off Battery saver", outcome = Outcome.Answer("Battery saver is off")), "turn it off again")
val done = ready.copy(parked = false)
val chats = listOf(
  Talk(1, listOf(turn(at(0,20,41), done)), touched = at(0,20,41)), Talk(2, listOf(saver, offs), touched = at(0,20,13)),
  Talk(3, listOf(pho, Turn(at(0,12,5), "which one is closer?", "Phở Hòa is, about 600 m away.", done = true)), touched = at(0,12,5)),
  Talk(4, listOf(turn(at(1,21,30), Work("đặt một ly cà phê sữa đá trên Grab","Grab",steps = steps, outcome = Outcome.STOPPED))), touched = at(1,21,30)),
  Talk(5, listOf(turn(at(3,7,0), Work("mở Spotify", outcome = Outcome.Answer("Opened Spotify")))), touched = at(3,7,0)))
val watch = listOf(Watching(1,"Grab","Báo cho tôi khi xe máy trên Grab dưới 45k",at(0,23,30),false))
@Composable fun Page(content: @Composable BoxScope.() -> Unit) = Box(Modifier.fillMaxSize().background(LocalLook.current.ground).padding(top = 32.dp, bottom = 16.dp), content = content)
val aon = none<AskActions>()
@Composable fun Over(a: Asking, leaving: Boolean = false) = Box(Modifier.fillMaxSize().background(c(0xDDE6EC))) { Rising(leaving, {}) { AskCard(a, aon, Modifier.padding(8.dp)) } }
@Composable fun Wide(h: Home, side: @Composable (Modifier) -> Unit) = Page { Row(Modifier.fillMaxSize()) { HomePage(h, on, Modifier.width(396.dp), today)
  Box(Modifier.weight(1f).fillMaxHeight().padding(end = 12.dp).clip(RoundedCornerShape(28.dp)).background(LocalLook.current.pane)) { side(Modifier.padding(vertical = 20.dp, horizontal = 8.dp)) } } }
@Composable fun Call(turns: List<Turn>, a: Asking, w: Work = Work()) = Box(Modifier.fillMaxSize().background(c(0xDDE6EC))) { Rising(false, {}) { ChatCard(turns, w, a, aon, on, Modifier.padding(8.dp)) } }
fun save(name: String, i: Image) = File("/tmp/shots/$name.jpg").writeBytes(i.encodeToData(EncodedImageFormat.JPEG, 82)!!.bytes)
/** [times] in ms, side by side. [step] is told each time before it is drawn. Frames are drawn every 16 ms, as on a phone. */
@OptIn(ExperimentalComposeUiApi::class)
fun film(name: String, times: List<Int>, w: Int = 380, h: Int = 800, dark: Boolean = false, big: Float = 1f, d: Float = 1f, step: (Int) -> Unit = {}, c: @Composable () -> Unit) = try {
  val s = ImageComposeScene((w*d).toInt(), (h*d).toInt(), Density(d, big)) { AgentTheme(font, if (dark) night else blue, c) }
  val all = Surface.makeRasterN32Premul((w*d).toInt()*times.size, (h*d).toInt())
  var t = 0
  for ((n, stop) in times.withIndex()) {
    while (t < stop) { step(t); s.render(t * 1_000_000L); t += 16; Thread.sleep(1) }
    all.canvas.drawImage(s.render(stop * 1_000_000L), n * w * d, 0f)
  }
  save(name, all.makeImageSnapshot()); s.close()
} catch (e: Throwable) { println("FAILED $name"); e.printStackTrace() }
fun pair(name: String, h: Int = 800, w: Int = 380, big: Float = 1f, c: @Composable () -> Unit) { film(name, listOf(1500), w, h, false, big, 1.5f, c = c); film(name + "-dark", listOf(1500), w, h, true, big, 1.5f, c = c) }

fun main() {
  File("/tmp/shots").mkdirs()
  pair("home") { Page { HomePage(Home(run, false, emptyList(), chats), on, today = today) } }
  film("empty", listOf(1500), d = 1.5f) { Page { HomePage(Home(chats = emptyList()), on, today = today) } }
  film("wide", listOf(1500), 880, 760, d = 1.3f) { Wide(Home(null, chats = chats, beside = true, selected = 3)) { ChatPage(chats[2], Work(), on, null, it) } }
  film("widenew", listOf(1500), 880, 760, dark = true, d = 1.3f) { Wide(Home(null, chats = chats, beside = true)) { ChatPage(null, Work(), on, null, it) } }
  film("chat", listOf(1500), d = 1.5f) { Page { ChatPage(Talk(1, listOf(saver, offs, turn(at(0,20,20), done))), Work(), on, {}) } }
  film("task", listOf(1500), h = 900, d = 1.5f) { Page { TaskPage(done.copy(trail = "x"), on, {}, {}) } }
  pair("call1", 700) { Call(emptyList(), Asking.Listening(.7f)) }
  pair("call2", 700) { Call(listOf(saver, offs), Asking.Ready) }
  film("call3", listOf(1500), h = 700, d = 1.5f) { Call(listOf(saver, offs), Asking.Listening(.7f)) }
  film("call4", listOf(1500), h = 800, d = 1.5f) { Call(listOf(pho, turn(at(0,20,20), run)), Asking.Ready, run) }
  film("call5", listOf(1500), h = 800, d = 1.5f) { Call(listOf(saver), Asking.Task(ride, "Grab", local = true)) }
  film("call6", listOf(1500), h = 800, dark = true, d = 1.5f) { Call(listOf(saver, turn(at(0,20,20), ready)), Asking.Ready, ready) }
  println("ok")
}
@Composable fun Over2(c: @Composable BoxScope.() -> Unit) = Box(Modifier.fillMaxSize().background(c(0x56809A)).padding(8.dp), Alignment.BottomCenter, content = c)
