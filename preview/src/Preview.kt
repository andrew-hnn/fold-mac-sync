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

val D = "../android/agent/src/main/res/font/lexend_"
val font = FontFamily(Font(File(D+"regular.ttf"), FontWeight.Normal), Font(File(D+"medium.ttf"), FontWeight.Medium), Font(File(D+"semibold.ttf"), FontWeight.SemiBold), Font(File(D+"bold.ttf"), FontWeight.Bold))
fun c(v: Long) = Color(0xFF000000 or v)
// A blue and an orange wallpaper, as Android would make them.
val blue = lightColorScheme(primary=c(0x415F91),inversePrimary=c(0xAAC7FF),primaryContainer=c(0xD6E3FF),onPrimaryContainer=c(0x284777),tertiaryContainer=c(0xFAD8FD),onPrimary=Color.White,secondaryContainer=c(0xDAE2F9),onSecondaryContainer=c(0x3E4759),tertiary=c(0x705575),onTertiary=Color.White,surface=c(0xF9F9FF),onSurface=c(0x191C20),onSurfaceVariant=c(0x44474E),outlineVariant=c(0xC4C6D0),surfaceBright=c(0xF9F9FF),surfaceContainer=c(0xEDEDF4),surfaceContainerHigh=c(0xE7E8EE),surfaceContainerHighest=c(0xE2E2E9),outline=c(0x74777F))
val night = darkColorScheme(primary=c(0xFFB68E),inversePrimary=c(0x8B4F26),primaryContainer=c(0x6F3811),onPrimaryContainer=c(0xFFDCC7),tertiaryContainer=c(0x494A1D),onPrimary=c(0x542200),secondaryContainer=c(0x5B4130),onSecondaryContainer=c(0xFFDCC7),tertiary=c(0xCACA93),onTertiary=c(0x323208),surface=c(0x19120D),onSurface=c(0xF0DFD6),onSurfaceVariant=c(0xD7C2B7),outlineVariant=c(0x52443B),surfaceBright=c(0x413731),surfaceContainer=c(0x261E18),surfaceContainerHigh=c(0x312822),surfaceContainerHighest=c(0x3C332D),outline=c(0x9F8D83))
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
@Composable fun Page(where: Glow = Glow.PAGE, moving: Boolean = false, content: @Composable BoxScope.() -> Unit) = Box(Modifier.fillMaxSize().background(LocalLook.current.ground).glow(where, moving).padding(top = 32.dp, bottom = 16.dp), content = content)
val sky = Turn(at(0,20,50), "why does the sky turn red at sunset?", "Because sunlight has a longer way through the air in the evening.\n\n- **Blue light** is scattered away on that way\n- **Red and orange** get through, and light up the clouds\n\nDust or thin clouds make the colours stronger.", done = true)
@Composable fun App() = Column(Modifier.fillMaxSize().background(c(0xFBFBF9)).padding(20.dp, 56.dp, 20.dp, 0.dp), Arrangement.spacedBy(18.dp)) {
  Box(Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(14.dp)).background(c(0xEDEDE9)).padding(16.dp, 12.dp)) { Text("cà phê sữa đá", color = c(0x1E1E1B)) }
  for ((n, p, k) in listOf(Triple("Tiệm Cà Phê Góc Phố","35.000đ",0xD9A36B),Triple("Nhà Rang 88","32.000đ",0x7FA38C),Triple("Quán Bà Sáu","42.000đ",0xC9705C),Triple("Sân Thượng Coffee","45.000đ",0x6F87B5),Triple("Mộc Trà & Cà Phê","49.000đ",0xB89B4E),Triple("Vườn Cà Phê","38.000đ",0x8D6E9E),Triple("Bệt Coffee","29.000đ",0x5E9AA3))) Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(72.dp).clip(RoundedCornerShape(16.dp)).background(c(k.toLong()))); Column { Text(n, color = c(0x1E1E1B), fontWeight = FontWeight.SemiBold); Text(p, color = c(0x5C5C57)) } } }
val aon = none<AskActions>()
@Composable fun Over(a: Asking, leaving: Boolean = false) = Box(Modifier.fillMaxSize().background(c(0xDDE6EC))) { App(); Rising(leaving, {}) { Melting(true) { AskCard(a, aon, Modifier.padding(20.dp)) } } }
@Composable fun Wide(h: Home, side: @Composable (Modifier) -> Unit) = Page(Glow.START) { Row(Modifier.fillMaxSize()) { ChatsPage(h, on, null, Modifier.width(396.dp), today)
  Box(Modifier.weight(1f).fillMaxHeight().padding(end = 12.dp).clip(RoundedCornerShape(28.dp)).background(LocalLook.current.glass.copy(alpha=.5f))) { side(Modifier.padding(vertical = 20.dp, horizontal = 8.dp)) } } }
@Composable fun Call(turns: List<Turn>, a: Asking, w: Work = Work()) = Box(Modifier.fillMaxSize().background(c(0xDDE6EC))) { App(); Rising(false, {}) { Melting(true) { ChatCard(turns, w, a, aon, on, Modifier.padding(20.dp)) } } }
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
  val set = Setup(mic = true, contacts = false, calendar = true, notifications = true, vietnamese = true, english = true, speaks = setOf("vi","en"), voice = true, shizukuRuns = true, screenControl = true, gemini = true, model = true, assistant = true, wake = false, history = true, services = listOf("Springboard"))
  val asks = Talk(9, listOf(sky.copy(id = 1), Turn(2, "and why is it blue at noon?", "", done = false)))
  val sa = none<SetupActions>()
  val only = System.getenv("ONLY").orEmpty().split(",").filter { it.isNotEmpty() }
  fun p(name: String, h: Int = 800, w: Int = 380, big: Float = 1f, c: @Composable () -> Unit) { if (only.isEmpty() || only.any { name.startsWith(it) }) pair(name, h, w, big, c) }
  p("home") { Page(Glow.START) { HomePage(Home(run, false, emptyList(), chats), on, hour = 20) } }
  p("start") { Page(Glow.START) { HomePage(Home(null, false, emptyList(), chats), on, hour = 9) } }
  p("list") { Page(Glow.LIST) { ChatsPage(Home(null, false, emptyList(), chats), on, {}, today = today) } }
  p("chat") { Page(Glow.CHAT, true) { ChatPage(asks, Work(), on, {}, "", {}) } }
  p("chat2") { Page(Glow.CHAT) { ChatPage(Talk(8, listOf(saver, turn(5, ready, ride))), ready, on, {}, "", {}) } }
  p("card1") { Call(emptyList(), Asking.Listening(.7f)) }
  p("card2") { Call(listOf(sky), Asking.Ready) }
  p("card3") { Call(emptyList(), Asking.Task(ride, "Grab", first = true)) }
  p("card4") { Call(emptyList(), Asking.Thinking) }
  p("card5", h = 420) { Call(listOf(sky, sky.copy(id = 3)), Asking.Ready) }
  p("about") { Page { AboutPage("Cà phê: sữa đá", 800, {}, {}) } }
  p("bighome", big = 1.6f) { Page(Glow.START) { HomePage(Home(run, true, watch, chats), on, hour = 20) } }
  p("wide", 760, 860) { Wide(Home(run, false, watch, chats, true, 3)) { ChatPage(asks, Work(), on, null, "", {}, it) } }
  p("setup") { Page { SetupPage(set, sa, {}, {}) } }
  p("setall") { Page { SetupPage(set.copy(contacts = true), sa, {}, {}) } }
  for (x in SetupPart.entries) p("part" + x.name.lowercase()) { Page { SetupPartPage(x, set, sa, {}) } }
  p("trouble") { Call(emptyList(), Asking.Trouble(ride, "Start Shizuku first", "It lets me work inside other apps, and it stops when the phone restarts.", "Open Shizuku", Missing.SHIZUKU)) }
  p("pick") { Box(Modifier.fillMaxSize()) { App(); Rising(false, {}) { Melting(false) { PickCard(Picked("Họp nhóm thứ Sáu lúc 15:00 ở Highlands Phạm Ngọc Thạch", event = "Friday, 15:00", place = "Highlands Phạm Ngọc Thạch"), none<PickActions>(), Modifier.padding(20.dp)) } } } }
  p("pickown") { Box(Modifier.fillMaxSize()) { App(); Rising(false, {}) { Melting(true) { PickCard(Picked("em xin nghỉ hôm nay", own = true, ways = listOf("More polite","Shorter","Fix mistakes"), way = "More polite", working = true), none<PickActions>(), Modifier.padding(20.dp)) } } } }
  p("bigsetup", big = 1.6f, w = 340) { Page { SetupPage(set, sa, {}, {}) } }
  p("bigpart", big = 1.6f, w = 340) { Page { SetupPartPage(SetupPart.APPS, set.copy(players = listOf("Cider", "Spotify")), sa, {}) } }
  p("bigcard", big = 1.6f, w = 340) { Call(emptyList(), Asking.Task(ride, "Grab", first = true)) }
  p("biglisten", big = 1.6f, w = 340) { Call(emptyList(), Asking.Listening(.7f)) }
  p("bigtrouble", big = 1.6f, w = 340) { Call(emptyList(), Asking.Trouble(ride, "Start Shizuku first", "It lets me work inside other apps, and it stops when the phone restarts.", "Open Shizuku", Missing.SHIZUKU)) }
  p("land", h = 360, w = 800) { Call(emptyList(), Asking.Task(ride, "Grab", first = true)) }
  p("w600", 800, 600) { Page(Glow.START) { Row(Modifier.fillMaxSize()) { ChatsPage(Home(run, false, watch, chats, true, 3), on, null, Modifier.width(270.dp), today)
    Box(Modifier.weight(1f).fillMaxHeight().padding(end = 12.dp).clip(RoundedCornerShape(28.dp)).background(LocalLook.current.glass.copy(alpha=.5f))) { ChatPage(asks.copy(turns = listOf(sky)), Work(), on, null, "", {}, Modifier.padding(vertical = 20.dp, horizontal = 8.dp)) } } } }
  println("ok")
}
