package io.github.andrewhnn.agent

import android.app.KeyguardManager
import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.KeyEvent
import io.github.andrewhnn.agent.task.Fn
import io.github.andrewhnn.agent.task.FunctionResult
import io.github.andrewhnn.agent.task.Functions
import io.github.andrewhnn.agent.task.Phone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** What came of a command. [opened] is true when another app came to the front, and [quiet] when the sound itself is the answer. */
class Did(val text: String, val opened: Boolean = false, val quiet: Boolean = false)

/**
 * Plays music and steers the player that runs. Cider starts it by its app function, without coming to the front, and any other player by Android's
 * request to search and play. Pausing and skipping are the keys of a headset, which Android gives to the player that was heard last.
 */
object Players {
    private const val CIDER = "com.cidercollective.cider"
    private const val YOUTUBE = "com.google.android.youtube"
    private const val APPLE = "com.apple.android.music"
    private val KNOWN = mapOf(Music.CIDER to CIDER, Music.APPLE to APPLE, Music.YOUTUBE to YOUTUBE)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("music", Context.MODE_PRIVATE)
    private val SEARCH = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)

    /** The apps that take a request to play something, as name and package. */
    fun all(ctx: Context): List<Pair<String, String>> = ctx.packageManager.queryIntentActivities(SEARCH, 0)
        .map { it.activityInfo.applicationInfo.loadLabel(ctx.packageManager).toString() to it.activityInfo.packageName }.distinctBy { it.second }
        .sortedBy { (_, app) -> listOf(CIDER, APPLE).indexOf(app).let { if (it < 0) 9 else it } }

    /** The one that plays when the request names none: the user's choice, or else Cider, because only that one starts out of sight. */
    fun usual(ctx: Context): String? = all(ctx).map { it.second }.let { all -> prefs(ctx).getString("player", null)?.takeIf { it in all } ?: all.firstOrNull() }
    fun use(ctx: Context, app: String) = prefs(ctx).edit().putString("player", app).apply()

    /** Does [command]. Null when it isn't about music, or names an app that takes no such request, so that Agent has to work in the app itself. */
    suspend fun run(ctx: Context, command: Command): Did? = withContext(Dispatchers.IO) {
        when (command) {
            is Command.Play -> play(ctx, command)
            is Command.Control -> control(ctx, command.media)
            is Command.Volume -> volume(ctx, command)
            else -> null
        }
    }

    private suspend fun play(ctx: Context, wish: Command.Play): Did? {
        val app = if (wish.on == null) usual(ctx) ?: return Did("I found no music app that takes requests on this phone.")
            else KNOWN[wish.on] ?: all(ctx).firstOrNull { it.first == wish.on }?.second ?: return null
        val label = runCatching { ctx.packageManager.getApplicationInfo(app, 0).takeIf { it.enabled }?.loadLabel(ctx.packageManager)?.toString() }.getOrNull() ?: return Did("${wish.on} isn't on this phone.")
        // Its own music is only paused, so it needn't come to the front.
        if (wish.what.isEmpty() && sessions(ctx)?.firstOrNull()?.app == app) {
            val audio = ctx.getSystemService(AudioManager::class.java)
            press(audio, KeyEvent.KEYCODE_MEDIA_PLAY)
            if (within(3_000) { audio.isMusicActive }) return Did("Playing", quiet = true)
        }
        if (app == CIDER && Phone.problem() == null) return if (wish.what.isEmpty()) cider(ctx, "resumeMusic") else cider(ctx, "playMusic", arguments(wish))
        // Android blocks these without a word, and then nothing would play.
        if (ctx.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return Did("Unlock the phone and ask again. $label has to come to the front to play.")
        if (!Front.visible) return Did("I couldn’t bring $label to the front, because Agent wasn’t in front any more. Ask again.")
        val asked = if (wish.what.isEmpty()) "Asked $label to play music" else "Asked $label to play “${wish.what}”"
        for (intent in listOfNotNull(search(wish, app), page(wish).takeIf { app == YOUTUBE })) try {
            ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return Did(asked, opened = true, quiet = true)
        } catch (_: ActivityNotFoundException) {} catch (_: SecurityException) {}
        return Did("$label doesn't take requests to play something.")
    }

    private fun search(wish: Command.Play, app: String) = Intent(SEARCH).setPackage(app).putExtra(SearchManager.QUERY, wish.what).apply {
        // Android's documented way to say what kind of thing the words name.
        @Suppress("DEPRECATION")
        val (focus, extra) = when (wish.tune) {
            Tune.SONG -> MediaStore.Audio.Media.ENTRY_CONTENT_TYPE to MediaStore.EXTRA_MEDIA_TITLE
            Tune.ARTIST -> MediaStore.Audio.Artists.ENTRY_CONTENT_TYPE to MediaStore.EXTRA_MEDIA_ARTIST
            Tune.ALBUM -> MediaStore.Audio.Albums.ENTRY_CONTENT_TYPE to MediaStore.EXTRA_MEDIA_ALBUM
            Tune.PLAYLIST -> MediaStore.Audio.Playlists.ENTRY_CONTENT_TYPE to MediaStore.EXTRA_MEDIA_PLAYLIST
            else -> "vnd.android.cursor.item/*" to null
        }
        putExtra(MediaStore.EXTRA_MEDIA_FOCUS, focus)
        extra?.let { putExtra(it, wish.what) }
    }
    private fun page(wish: Command.Play) = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results").buildUpon().appendQueryParameter("search_query", wish.what).build()).setPackage(YOUTUBE)

    /** Cider answers with a sentence about what it did. */
    private suspend fun cider(ctx: Context, name: String, arguments: String = "{}"): Did {
        val result = try {
            Phone.use(ctx) { phone -> Functions("[]") { app, id, given -> phone.call(app, id, given) }.run(Fn(CIDER, "com.cidercollective.cider.playback.CiderAppFunctions#$name"), arguments) }
        } catch (_: TimeoutCancellationException) { FunctionResult.Failed("No answer") } catch (e: CancellationException) { throw e } catch (e: Exception) { FunctionResult.Failed(e.javaClass.simpleName) }
        if (result is FunctionResult.Done) return Did(spoken(result.output).ifEmpty { "Asked Cider to play" }, quiet = true)
        val why = (result as? FunctionResult.Failed)?.why.orEmpty()
        Log.w("AgentProbe", "Cider's $name didn't work")
        return Did(if (why.contains("Timed out") || why.contains("No answer")) "Cider hasn't answered yet, so I can't tell whether it plays." else "Cider couldn't play that." + REASON.find(why)?.let { " It says: ${it.groupValues[1].trim().take(200)}" }.orEmpty())
    }
    private val REASON = Regex("AppFunction\\w*Exception: (.+?)(?:\\(code|$)")

    // The player that runs

    private suspend fun control(ctx: Context, media: Media): Did {
        val audio = ctx.getSystemService(AudioManager::class.java)
        return when (media) {
            Media.PAUSE -> {
                val heard = audio.isMusicActive
                // Also when nothing is heard here: it can play on a speaker.
                press(audio, KeyEvent.KEYCODE_MEDIA_PAUSE)
                if (!heard) Did("Nothing is playing on this phone") else if (within(2_000) { !audio.isMusicActive }) Did("Paused", quiet = true) else Did("I asked it to pause, but something still plays")
            }
            Media.RESUME -> {
                press(audio, KeyEvent.KEYCODE_MEDIA_PLAY)
                if (within(3_000) { audio.isMusicActive }) Did("Playing", quiet = true)
                // Android forgets the last player after a while.
                else if (usual(ctx) == CIDER && Phone.problem() == null) cider(ctx, "resumeMusic")
                else Did("There’s nothing to go on with. Tell me what to play.")
            }
            Media.NEXT, Media.PREVIOUS -> {
                val before = sessions(ctx)
                if (before?.isEmpty() == true && !audio.isMusicActive) return Did("Nothing is playing")
                press(audio, if (media == Media.NEXT) KeyEvent.KEYCODE_MEDIA_NEXT else KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                val old = before?.firstOrNull()?.title.orEmpty()
                var now = ""
                if (old.isNotEmpty()) for (i in 1..6) { delay(300); now = sessions(ctx)?.firstOrNull()?.title.orEmpty(); if (now.isNotEmpty() && now != old) break }
                if (now.isNotEmpty() && now != old) Did("Now $now", quiet = true)
                // Going back begins the same song again when it has played for a while.
                else if (before == null) Did(if (media == Media.PREVIOUS) "Asked for the previous song" else "Asked for the next song", quiet = true)
                else if (media == Media.PREVIOUS) Did("Went back", quiet = true)
                else if (now.isNotEmpty()) Did("I asked for the next one, but it’s still $old") else Did("Skipped", quiet = true)
            }
            Media.PLAYING -> {
                Phone.problem()?.let { return Did("I can’t see what’s playing. $it") }
                val all = sessions(ctx) ?: return Did("I couldn’t read what’s playing.")
                val now = all.firstOrNull() ?: return Did(if (audio.isMusicActive) "Something is playing, but its app doesn’t say what." else "Nothing is playing on this phone")
                val label = runCatching { ctx.packageManager.getApplicationInfo(now.app, 0).loadLabel(ctx.packageManager).toString() }.getOrDefault(now.app)
                Did(now.title.ifEmpty { "Something without a title" } + if (now.playing) ", in $label" else ", paused in $label")
            }
            Media.MUTE, Media.UNMUTE -> {
                val mute = media == Media.MUTE
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
                if (within(500) { audio.isStreamMute(AudioManager.STREAM_MUSIC) == mute }) Did(if (mute) "Media sound is off" else "Media sound is on, at ${percent(audio)}%", quiet = true)
                else Did("The phone didn’t change the sound")
            }
        }
    }

    /** Null when Agent can't see them. */
    private suspend fun sessions(ctx: Context): List<Session>? = if (Phone.problem() != null) null else try { Phone.use(ctx) { Session.parse(it.players()) } }
        catch (_: TimeoutCancellationException) { null } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("AgentProbe", "The players can't be read: ${e.javaClass.simpleName}"); null }

    private fun press(audio: AudioManager, key: Int) {
        val at = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) audio.dispatchMediaKeyEvent(KeyEvent(at, at, action, key, 0))
    }

    private suspend fun within(ms: Long, done: () -> Boolean): Boolean {
        val end = SystemClock.uptimeMillis() + ms
        while (!done()) { if (SystemClock.uptimeMillis() >= end) return false; delay(100) }
        return true
    }

    // How loud it is

    private fun percent(audio: AudioManager) = audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

    private suspend fun volume(ctx: Context, wish: Command.Volume): Did {
        val audio = ctx.getSystemService(AudioManager::class.java)
        val now = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val wanted = level(wish, now, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
        val there = { audio.getStreamVolume(AudioManager.STREAM_MUSIC) == wanted }
        if (there()) return Did("The volume is ${if (wish.to == null) "already " else ""}at ${percent(audio)}%", quiet = true)
        runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, wanted, AudioManager.FLAG_SHOW_UI) }
        // Android 17 ignores this without a word from an app that it takes for one in the background.
        if (!within(500, there) && Phone.problem() == null) {
            try { Phone.use(ctx) { it.loud(wanted) } } catch (_: TimeoutCancellationException) {} catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("AgentProbe", "The volume couldn't be set", e) }
            within(500, there)
        }
        return if (there()) Did("Volume at ${percent(audio)}%", quiet = true) else Did("The phone kept the volume at ${percent(audio)}%")
    }
}
