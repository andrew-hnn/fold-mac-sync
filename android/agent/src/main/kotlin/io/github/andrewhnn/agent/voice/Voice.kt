package io.github.andrewhnn.agent.voice

import android.content.Context
import android.media.AudioManager
import android.util.Log
import io.github.andrewhnn.agent.chat.Chat
import io.github.andrewhnn.agent.chat.Turn
import io.github.andrewhnn.agent.task.Outcome
import io.github.andrewhnn.agent.ui.said
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** When Agent reads its answers aloud. */
enum class Aloud { ALWAYS, SPOKEN, NEVER }

/**
 * Reads the answers of a chat aloud, on the phone, so that it may also read the private ones. Only while the user has that chat in front of
 * them: what is said to an empty screen could be heard by anyone. A newer request ends the answer to the one before.
 */
object Voice {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The turn whose answer is read, or will be when it comes. [since] is when it was asked, or when its chat went out of sight. */
    private data class Due(val talk: Long, val turn: Long, val since: Long)
    private val due = MutableStateFlow<Due?>(null)
    /** The chat whose last request was spoken. */
    @Volatile private var spoken: Long? = null

    private val mutable = MutableStateFlow<Long?>(null)
    /** The turn that is heard now. */
    val now: StateFlow<Long?> = mutable.asStateFlow()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
    fun aloud(ctx: Context) = Aloud.entries.firstOrNull { it.name == prefs(ctx).getString("aloud", null) } ?: Aloud.SPOKEN
    fun set(ctx: Context, aloud: Aloud) {
        prefs(ctx).edit().putString("aloud", aloud.name).apply()
        if (aloud == Aloud.NEVER) hush()
    }

    /** The user speaks a request in the chat [talk]. Agent is quiet while it listens. */
    fun spoke(talk: Long) { spoken = talk; hush() }
    /** The user typed or tapped the next request. */
    fun typed() { spoken = null; hush() }

    /** A new [turn] of the chat [talk] begins. */
    fun asked(ctx: Context, talk: Long, turn: Long) {
        val wanted = when (aloud(ctx)) { Aloud.ALWAYS -> true; Aloud.SPOKEN -> spoken == talk; Aloud.NEVER -> false }
        due.value = if (wanted && VoiceModel.ready(ctx)) Due(talk, turn, System.currentTimeMillis()) else null
    }

    /** Silence at once, and nothing more of this answer. */
    fun hush() { due.value = null; Player.cut() }

    /** Reads what the user asks in the chat [talk] for as long as the caller shows it. */
    suspend fun follow(ctx: Context, talk: Long) {
        idle?.cancel()
        due.value?.let { if (it.talk != talk || System.currentTimeMillis() - it.since > KEEP_MS) due.compareAndSet(it, null) }
        try {
            due.collectLatest { next -> if (next?.talk == talk) withContext(Dispatchers.Default) { read(ctx.applicationContext, next) } }
        } finally {
            Player.cut()
            // An answer that hasn't begun may go on in the same chat on Agent's own page. One that was cut off doesn't begin again.
            due.value?.takeIf { it.talk == talk }?.let { due.compareAndSet(it, if (begun == it.turn) null else it.copy(since = System.currentTimeMillis())) }
            mutable.value = null
            idle = scope.launch { delay(IDLE_MS); Speaker.release() }
        }
    }
    @Volatile private var idle: Job? = null
    /** The last turn that was heard, or a part of it. */
    @Volatile private var begun: Long? = null

    private suspend fun read(ctx: Context, next: Due) {
        val audio = ctx.getSystemService(AudioManager::class.java)
        try {
            coroutineScope {
                val lines = Channel<String>(Channel.UNLIMITED)
                launch {
                    val script = Script()
                    fun turn(id: Long) = Chat.all.map { all -> all?.with(id)?.turns?.firstOrNull { it.id == id } }
                    // The turn is written down a moment after it began. When it is gone after that, the user removed it.
                    turn(next.turn).dropWhile { it == null }.transformWhile { emit(it); it != null && !it.told }.collect { t ->
                        if (t != null) script.more(t.words, t.told).forEach { lines.send(it) }
                    }
                    lines.close()
                }
                // It loads while the answer is still being found.
                launch { Speaker.load(ctx) }
                // One sentence is made while the one before is heard.
                val sounds = Channel<Sound>(1)
                launch {
                    for (line in lines) {
                        // With the volume at zero nobody hears it, and it would only cost battery.
                        if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) break
                        sounds.send(Speaker.say(ctx, line))
                    }
                    lines.cancel()
                    sounds.close()
                }
                Player.play(ctx, sounds) { begun = next.turn; mutable.value = next.turn }
                // Without the sound the rest is of no use.
                coroutineContext.cancelChildren()
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            // The answer is on the screen. Its words never get into the log.
            Log.w("AgentVoice", "Couldn't read the answer aloud: ${e.javaClass.simpleName}")
        } finally { mutable.value = null }
        due.compareAndSet(next, null)
    }

    /** After this long in an unseen chat, an answer isn't read any more. */
    private const val KEEP_MS = 30_000L
    private const val IDLE_MS = 60_000L
}

/** Nothing will be added to what the voice says of this turn. A task that asks something has ended too, and the answer to it is a new turn. */
private val Turn.told get() = if (work != null) work.outcome != null else done

/** What the voice says of this turn so far. */
private val Turn.words: String get() {
    if (work == null) return listOfNotNull(text.ifEmpty { null }, trouble?.takeIf { done && it != Outcome.STOPPED.text }).joinToString("\n\n")
    val outcome = work.outcome?.takeIf { it != Outcome.STOPPED } ?: return ""
    return outcome.said()
}
