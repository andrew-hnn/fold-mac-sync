package io.github.andrewhnn.agent.voice

import android.content.Context
import android.media.AudioManager
import android.util.Log
import io.github.andrewhnn.agent.Mic
import io.github.andrewhnn.agent.chat.Chat
import io.github.andrewhnn.agent.chat.Talks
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** When Agent reads its answers aloud. */
enum class Aloud { ALWAYS, SPOKEN, NEVER }

/**
 * Reads the answers of a chat aloud, on the phone, so that it may also read the private ones. Only while the user has that chat in front of
 * them: what is said to an empty screen could be heard by anyone. A new request ends the answer that is being read, and one that is still to come waits for its turn.
 */
object Voice {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The turn whose answer is read when it comes, without its first [skip] sentences. [since] is when it was asked, or when its chat went out of sight. */
    private data class Due(val talk: Long, val turn: Long, val since: Long, val skip: Int = 0)
    private val due = MutableStateFlow<List<Due>>(emptyList())
    /** The chat whose last request was spoken. */
    @Volatile private var spoken: Long? = null
    /** The turn that is heard now, and how many of its sentences were heard to their end. */
    @Volatile private var begun: Long? = null
    @Volatile private var over = 0
    /** The turn that is read, from before its first sound. */
    @Volatile private var reading: Long? = null
    /** Two chats can be open, one over the other. */
    private val one = Mutex()
    /** The chat goes to another page, and the voice waits for it there. */
    private val moving = MutableStateFlow(false)

    private val mutable = MutableStateFlow<Long?>(null)
    /** The turn that is heard now. */
    val now: StateFlow<Long?> = mutable.asStateFlow()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
    fun aloud(ctx: Context) = Aloud.entries.firstOrNull { it.name == prefs(ctx).getString("aloud", null) } ?: Aloud.SPOKEN
    fun set(ctx: Context, aloud: Aloud) {
        prefs(ctx).edit().putString("aloud", aloud.name).apply()
        if (aloud == Aloud.NEVER) silence()
    }

    fun reader(ctx: Context) = Reader.entries.firstOrNull { it.name == prefs(ctx).getString("reader", null) } ?: Reader.entries.first()
    /** Takes [reader] from now on, and lets the user hear it. */
    fun choose(ctx: Context, reader: Reader) {
        prefs(ctx).edit().putString("reader", reader.name).apply()
        hush()
        // Also an answer that is about to be heard, or the sample would wait for its end.
        reading?.let { turn -> due.update { all -> all.filter { it.turn != turn } } }
        if (silent(ctx)) return
        val app = ctx.applicationContext
        trial = scope.launch {
            try {
                one.withLock {
                    idle?.cancel()
                    try {
                        coroutineScope {
                            val sounds = Channel<Sound>(1)
                            launch {
                                for (line in listOf("Chào bạn, mình là ${reader.title}.", "I can read English, too.")) Speaker.say(app, line)?.let { sounds.send(it) }
                                sounds.close()
                            }
                            Player.play(app, sounds, onStart = {}, onNext = {})
                            coroutineContext.cancelChildren()
                        }
                    } finally { rest() }
                }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                Log.w("AgentVoice", "Couldn't play the voice: ${e.javaClass.simpleName}")
            }
        }
    }
    @Volatile private var trial: Job? = null
    /** Ends the sample, because Setup is out of sight. */
    fun endSample() { trial?.takeIf { it.isActive }?.let { it.cancel(); Player.cut() } }
    /** With the volume at zero nobody hears it, and it would only cost battery. */
    fun silent(ctx: Context) = ctx.getSystemService(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_MUSIC) == 0

    /** The user speaks a request in the chat [talk]. Nothing is read while Agent listens. */
    fun spoke(talk: Long) { spoken = talk; hush() }
    /** The user typed the next request. */
    fun typed() { spoken = null; hush() }

    /** A new [turn] of the chat [talk] begins. */
    fun asked(ctx: Context, talk: Long, turn: Long) {
        val wanted = when (aloud(ctx)) { Aloud.ALWAYS -> true; Aloud.SPOKEN -> spoken == talk; Aloud.NEVER -> false }
        if (wanted && VoiceModel.ready(ctx)) due.update { (it + Due(talk, turn, System.currentTimeMillis())).takeLast(MOST) }
    }

    /** Ends the answer that is heard now, at once. */
    fun hush() {
        trial?.cancel()
        begun?.let { turn -> due.update { all -> all.filter { it.turn != turn } } }
        Player.cut()
    }
    /** Also forgets the answers that are still to come. */
    fun silence() { trial?.cancel(); due.value = emptyList(); Player.cut() }

    /** The chat is about to open on another page, where the answer goes on with the sentence that was heard last. */
    fun move() {
        val turn = begun ?: return
        moving.value = true
        due.update { all -> all.map { if (it.turn == turn) it.copy(skip = it.skip + over) else it } }
        begun = null
        Player.cut()
    }

    /** Reads what the user asks in the chat [talk] for as long as the caller shows it. */
    suspend fun follow(ctx: Context, talk: Long): Unit = coroutineScope {
        idle?.cancel()
        due.update { all -> all.filter { it.talk != talk || System.currentTimeMillis() - it.since <= KEEP_MS } }
        try {
            // It loads while the first answer is still being found.
            launch(Dispatchers.Default) { due.first { all -> all.any { it.talk == talk } }; runCatching { Speaker.load(ctx) } }
            var current: Due? = null
            combine(due, Chat.all, Mic.busy, moving) { all, chats, listening, moves ->
                current = if (listening || moves) null else all.firstOrNull { it == current }
                    ?: all.firstOrNull { d -> d.talk == talk && chats?.turn(d.turn)?.words?.isNotEmpty() == true }
                current
            }.distinctUntilChanged().collectLatest { next ->
                if (next != null) withContext(Dispatchers.Default) { one.withLock { read(ctx.applicationContext, next) } }
            }
        } finally {
            moving.value = false
            // An answer that hasn't begun may go on in the same chat on Agent's own page. One that was cut off doesn't begin again.
            due.update { all -> all.filter { it.talk != talk || it.turn != begun }.map { if (it.talk == talk) it.copy(since = System.currentTimeMillis()) else it } }
            rest()
        }
    }
    /** Gives the memory back after a while. */
    private fun rest() { idle?.cancel(); idle = scope.launch { delay(IDLE_MS); Speaker.release() } }
    @Volatile private var idle: Job? = null

    private suspend fun read(ctx: Context, next: Due) {
        idle?.cancel()
        reading = next.turn
        try {
            coroutineScope {
                val lines = Channel<String>(Channel.UNLIMITED)
                launch {
                    val script = Script()
                    var skip = next.skip
                    // When it is gone, the user removed it.
                    Chat.all.map { it?.turn(next.turn) }.transformWhile { emit(it); it != null && !it.told }.collect { t ->
                        val words = t?.words ?: return@collect
                        val vi = Language.vietnamese(words) ?: false
                        for (line in script.more(words, t.told)) if (skip > 0) skip-- else lines.send(Numbers.read(line, vi))
                    }
                    lines.close()
                }
                // One sentence is made while the one before is heard.
                val sounds = Channel<Sound>(1)
                launch {
                    for (line in lines) {
                        if (silent(ctx)) break
                        Speaker.say(ctx, line)?.let { sounds.send(it) }
                    }
                    lines.cancel()
                    sounds.close()
                }
                Player.play(ctx, sounds, onStart = { over = 0; begun = next.turn; mutable.value = next.turn }, onNext = { over++ })
                // Without the sound the rest is of no use.
                coroutineContext.cancelChildren()
            }
            due.update { it - next }
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            // The answer is on the screen. Its words never get into the log.
            Log.w("AgentVoice", "Couldn't read the answer aloud: ${e.javaClass.simpleName}")
            due.update { it - next }
        } finally {
            // Cut off by more than the end of its chat, it doesn't begin again either.
            if (begun == next.turn) { due.update { all -> all.filter { it.turn != next.turn } }; begun = null }
            mutable.value = null
            reading = null
        }
    }

    /** After this long in an unseen chat, an answer isn't read any more. */
    private const val KEEP_MS = 30_000L
    private const val IDLE_MS = 60_000L
    private const val MOST = 20
}

private fun Talks.turn(id: Long) = with(id)?.turns?.firstOrNull { it.id == id }

/** Nothing will be added to what the voice says of this turn. A task that asks something has ended too, and the answer to it is a new turn. */
private val Turn.told get() = if (work != null) work.outcome != null else done

/** What the voice says of this turn so far. */
private val Turn.words: String get() {
    if (work == null) return if (trouble == Outcome.STOPPED.text) "" else listOfNotNull(text.ifEmpty { null }, trouble).joinToString("\n\n")
    val outcome = work.outcome?.takeIf { it != Outcome.STOPPED } ?: return ""
    return outcome.said()
}
