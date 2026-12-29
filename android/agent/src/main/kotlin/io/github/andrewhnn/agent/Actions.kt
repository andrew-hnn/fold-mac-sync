package io.github.andrewhnn.agent

import android.Manifest
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.util.Log
import io.github.andrewhnn.agent.task.HiddenScreen
import io.github.andrewhnn.agent.task.Phone as Shell
import io.github.andrewhnn.agent.task.Pick
import io.github.andrewhnn.agent.task.Purpose
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.LocalTime

/** Carries out a [Command]. Calls stop at the dialer, so the user makes the call. */
object Actions {
    private fun launchers(ctx: Context) =
        ctx.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)

    fun apps(ctx: Context): List<String> = launchers(ctx).map { it.loadLabel(ctx.packageManager).toString() }

    /** The installed app named in [text], as label and package. The longest name wins. */
    fun appIn(ctx: Context, text: String): Pair<String, String>? = appsIn(ctx, text).maxByOrNull { it.first.length }
    /** The app to work in: the one that is named, or Settings for a question about the phone itself. */
    fun appFor(ctx: Context, text: String): Pair<String, String>? = appIn(ctx, text) ?: if (!Purpose.device(text)) null else
        launchers(ctx).firstOrNull { it.activityInfo.packageName == SETTINGS }?.let { it.loadLabel(ctx.packageManager).toString() to SETTINGS }
    private const val SETTINGS = "com.android.settings"
    // A shop that the user picked can be called like another app.
    fun appsIn(ctx: Context, said: String): List<Pair<String, String>> = Purpose.bare(Pick.without(said)).let { text -> launchers(ctx)
        .map { it.loadLabel(ctx.packageManager).toString() to it.activityInfo.packageName }
        .filter { (label, _) -> Regex("(?i)(?<![\\p{L}\\p{N}])${Regex.escape(label)}(?![\\p{L}\\p{N}])").containsMatchIn("$text ${text.replace(JOINED, " ")}") } }
    /** "GrabBike" names Grab. */
    private val JOINED = Regex("(?<=\\p{Ll})(?=\\p{Lu})")

    /** The [app] with another one that shows some of its pages: a browser for an installed web app, Samsung's Device care, its Modes (with Do not disturb) and the search for Settings. */
    fun web(ctx: Context, app: String): Pair<String, Set<String>>? = when {
        app == "com.android.settings" -> app to setOf("com.samsung.android.lool", "com.android.settings.intelligence", "com.samsung.android.app.routines")
        app.startsWith("org.chromium.webapk.") -> runCatching {
            ctx.packageManager.getApplicationInfo(app, PackageManager.GET_META_DATA).metaData?.getString("org.chromium.webapk.shell_apk.runtimeHost")
        }.getOrNull()?.let { app to setOf(it) }
        else -> null
    }

    /** Whether [app] is a browser, or a web app that one shows. */
    fun browser(ctx: Context, app: String) = HiddenScreen.web(app) ||
        ctx.packageManager.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE), PackageManager.MATCH_ALL).any { it.activityInfo.packageName == app }

    /** Whether an app is known to show nothing private, so that Gemini may go on in it without being asked for. A kind of app that nobody thought of isn't. */
    fun open(ctx: Context, app: String) = !personal(ctx, app) && (OPEN.containsMatchIn(app) ||
        runCatching { ctx.packageManager.getApplicationInfo(app, 0).category }.getOrNull() in setOf(ApplicationInfo.CATEGORY_MAPS, ApplicationInfo.CATEGORY_NEWS, ApplicationInfo.CATEGORY_GAME, ApplicationInfo.CATEGORY_VIDEO, ApplicationInfo.CATEGORY_AUDIO))
    private val OPEN = Regex("^com\\.(?:android\\.settings|android\\.vending|google\\.android\\.(?:apps\\.maps|youtube|deskclock|calculator)|sec\\.android\\.app\\.(?:clockpackage|popupcalculator)|samsung\\.android\\.lool|grabtaxi|sec\\.android\\.daemonapp|google\\.android\\.apps\\.weather)(?:$|\\.)")

    /**
     * Whether an app shows what should stay on the phone, so that Gemini never works in it: calendar, mail, messages, contacts, calls,
     * pictures, files and social apps, Agent itself, and installed web apps, because those are usually a school's or a company's own. Android knows
     * no kind for notes, health, money or passwords, so those go by their names.
     */
    fun personal(ctx: Context, app: String) = app == ctx.packageName || HiddenScreen.web(app) || PERSONAL.any { isA(ctx, app, it) } ||
        // Samsung's file app doesn't say that it is one, but it shows the downloads.
        listOf(Intent.ACTION_DIAL, DownloadManager.ACTION_VIEW_DOWNLOADS).any { action -> ctx.packageManager.queryIntentActivities(Intent(action), 0).any { it.activityInfo.packageName == app } } ||
        runCatching { ctx.packageManager.getApplicationInfo(app, 0).category }.getOrNull() == ApplicationInfo.CATEGORY_SOCIAL ||
        PRIVATE.containsMatchIn("$app ${runCatching { ctx.packageManager.getApplicationInfo(app, 0).loadLabel(ctx.packageManager) }.getOrDefault("")}")
    private val PRIVATE = Regex("(?i)bank|health|sức kh[oỏ]|fitness|medic|wallet|momo|zalopay|paypal|password|mật khẩu|authenticator|bitwarden|lastpass|keepass|proton|vneid|vssid|vietcom|techcom|vietin|sacom|bidv|\\btp ?b|(?<![\\p{L}])(?:notes?|notion|obsidian|onenote|evernote|keep|ghi chú|ví)(?![\\p{L}])")
    fun calendar(ctx: Context, app: String) = isA(ctx, app, Intent.CATEGORY_APP_CALENDAR)
    private fun isA(ctx: Context, app: String, category: String) =
        ctx.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category), 0).any { it.activityInfo.packageName == app }
    private val PERSONAL = listOf(Intent.CATEGORY_APP_CALENDAR, Intent.CATEGORY_APP_EMAIL, Intent.CATEGORY_APP_MESSAGING, Intent.CATEGORY_APP_CONTACTS, Intent.CATEGORY_APP_GALLERY, Intent.CATEGORY_APP_FILES)

    /** What was done, or null when this needs Gemma or Gemini after all. */
    fun run(ctx: Context, command: Command): String? = try {
        when (command) {
            is Command.OpenApp -> {
                val info = launchers(ctx).firstOrNull { it.loadLabel(ctx.packageManager).toString() == command.label }?.activityInfo
                val intent = info?.let { ctx.packageManager.getLaunchIntentForPackage(it.packageName) }
                intent?.let { ctx.startActivity(it); "Opened ${command.label}" }
            }
            is Command.Timer -> {
                start(ctx, Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, command.seconds).putExtra(AlarmClock.EXTRA_SKIP_UI, true))
                "Timer set for " + listOf(command.seconds / 3600 to "h", command.seconds / 60 % 60 to "min", command.seconds % 60 to "s")
                    .filter { it.first > 0 }.joinToString(" ") { "${it.first} ${it.second}" }
            }
            is Command.Alarm -> {
                val time = LocalTime.of(command.hour, command.minute)
                // Android sets the next occurrence, which isn't tomorrow when the time is still to come today.
                if (command.tomorrow && time.isAfter(LocalTime.now())) null
                else {
                    start(ctx, Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, command.hour)
                        .putExtra(AlarmClock.EXTRA_MINUTES, command.minute).putExtra(AlarmClock.EXTRA_SKIP_UI, true))
                    "Alarm set for $time"
                }
            }
            is Command.Call -> number(ctx, command.name)?.let { (name, number) ->
                start(ctx, Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
                "Ready to call $name"
            }
            // Needs the shell, see set().
            is Command.Set -> null
            // See Players.
            is Command.Play, is Command.Control, is Command.Volume -> null
            is Command.Flashlight -> {
                val cameras = ctx.getSystemService(CameraManager::class.java)
                cameras.cameraIdList.firstOrNull { cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }?.let {
                    cameras.setTorchMode(it, command.on)
                    if (command.on) "Flashlight on" else "Flashlight off"
                }
            }
        }
    } catch (_: ActivityNotFoundException) { null }

    /** Does any simple command that needs nothing more from the user. Null when it needs Gemma or Gemini after all. */
    suspend fun carryOut(ctx: Context, command: Command): Did? = when (command) {
        is Command.Set -> set(ctx, command)?.let { Did(it) }
        is Command.Play, is Command.Control, is Command.Volume -> Players.run(ctx, command)
        else -> run(ctx, command)?.let { Did(it, opened = command is Command.OpenApp) }
    }

    /** Sets or reads one of the phone's settings without opening a page. Null when the phone didn't take it, and then the page in Settings can still do it. */
    suspend fun set(ctx: Context, command: Command.Set): String? = withContext(Dispatchers.IO) {
        val name = command.switch.name
        try {
            Shell.use(ctx) { phone ->
                command.on?.let { phone.turn(name, it) }
                val wanted = command.on?.let { if (it) 1 else 0 }
                var now = phone.state(name)
                // Some radios take a second or two.
                for (i in 1..12) { if (wanted == null || now == wanted) break; delay(250); now = phone.state(name) }
                if (now < 0 || wanted != null && now != wanted) null else "${command.switch.label} is ${if (now == 1) "on" else "off"}"
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("AgentProbe", "$name couldn't be set directly", e); null }
    }

    private fun start(ctx: Context, intent: Intent) = ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    /** Names of people with a phone number, favourites first, for the recogniser to listen for. */
    fun people(ctx: Context, limit: Int = 200): List<String> {
        if (!mayReadContacts(ctx)) return emptyList()
        val names = linkedSetOf<String>()
        ctx.contentResolver.query(Phone.CONTENT_URI, arrayOf(Phone.DISPLAY_NAME), null, null, "${Phone.STARRED} DESC, ${Phone.DISPLAY_NAME}")?.use { c ->
            while (c.moveToNext() && names.size < limit) c.getString(0)?.takeIf { it.isNotBlank() }?.let(names::add)
        }
        return names.toList()
    }

    private fun mayReadContacts(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** The one contact with this name, or null when none or several fit. "Mum" and "Mom" are the same person. */
    private fun number(ctx: Context, name: String): Pair<String, String>? {
        if (!mayReadContacts(ctx)) return null
        val other = when (name.lowercase()) { "mum" -> "mom"; "mom" -> "mum"; else -> null }
        return find(ctx, name) ?: other?.let { find(ctx, it) }
    }

    private fun find(ctx: Context, name: String): Pair<String, String>? {
        val uri = Uri.withAppendedPath(Phone.CONTENT_FILTER_URI, Uri.encode(name))
        val found = mutableListOf<Triple<Long, String, String>>()
        ctx.contentResolver.query(uri, arrayOf(Phone.CONTACT_ID, Phone.DISPLAY_NAME, Phone.NUMBER), null, null, "${Phone.IS_SUPER_PRIMARY} DESC")?.use { c ->
            while (c.moveToNext()) found += Triple(c.getLong(0), c.getString(1).orEmpty(), c.getString(2).orEmpty())
        }
        val people = found.filter { it.third.isNotEmpty() }.let { all -> all.filter { it.second.equals(name, ignoreCase = true) }.ifEmpty { all } }
        return people.firstOrNull()?.takeIf { p -> people.all { it.first == p.first } }?.let { it.second to it.third }
    }
}
