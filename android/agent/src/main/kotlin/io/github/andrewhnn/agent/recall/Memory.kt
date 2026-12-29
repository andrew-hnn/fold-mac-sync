package io.github.andrewhnn.agent.recall

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger
import java.time.ZoneId

/**
 * What was on the screen, in a database in Agent's own folder. It has no way out of the phone: Agent isn't part of Android's backup,
 * and neither Gemini nor a log gets any of it. Pages go after [KEEP_DAYS] days, screenshots when the user deletes the picture.
 */
class Memory private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "memory.db", null, 2), Earlier {
    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
        // What is deleted is overwritten, not only marked as free.
        db.rawQuery("PRAGMA secure_delete=ON", null).use { it.moveToFirst() }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE moment(id INTEGER PRIMARY KEY, time INTEGER NOT NULL, app TEXT NOT NULL, label TEXT NOT NULL, title TEXT NOT NULL, text TEXT NOT NULL, picture TEXT UNIQUE)")
        db.execSQL("CREATE INDEX moment_time ON moment(time)")
        // Holds the plain words, because Android's own tokenizers don't know that "đ" can be typed as "d".
        db.execSQL("CREATE VIRTUAL TABLE words USING fts4(text)")
        onUpgrade(db, 1, 2)
    }

    override fun onUpgrade(db: SQLiteDatabase, from: Int, to: Int) {
        // Screenshots that aren't to be read again: forgotten by the user, or private.
        db.execSQL("CREATE TABLE gone(picture TEXT PRIMARY KEY)")
    }

    /** Goes up when the user forgets something. What was read before that must not be kept any more. */
    private val forgets = AtomicInteger()
    val stamp get() = forgets.get()

    /**
     * Keeps [m], as one with the page before when the user is still on it. [stamp] is from before the reading. Null when [m] may not be kept,
     * because the user has forgotten something since then or [allowed] says no.
     */
    fun keep(m: Moment, stamp: Int, allowed: () -> Boolean): Moment? = change { db ->
        if (stamp != forgets.get() || !allowed()) return@change null
        val last = if (m.picture != null) emptyList() else read(db.rawQuery("SELECT * FROM moment WHERE picture IS NULL AND app = ? ORDER BY time DESC LIMIT 5", arrayOf(m.app)))
        // The title bar of a page that was loading can be older, when another tab was read meanwhile.
        val before = last.firstOrNull()?.takeIf(m::continues) ?: last.firstOrNull(m::completes)
        val now = if (before != null) m.after(before) else m
        if (now.id != 0L && now.lines == before?.lines) return@change before
        val row = ContentValues().apply {
            put("time", now.time); put("app", now.app); put("label", now.label); put("title", now.title); put("text", now.lines.joinToString("\n")); put("picture", now.picture)
        }
        val id = if (now.id != 0L) now.id.also { db.update("moment", row, "id = ?", arrayOf("$it")) } else db.insertWithOnConflict("moment", null, row, SQLiteDatabase.CONFLICT_IGNORE)
        if (id < 0) return@change null
        db.delete("words", "docid = ?", arrayOf("$id"))
        db.insertOrThrow("words", null, ContentValues().apply { put("docid", id); put("text", plain("${now.label} ${now.title}") + "\n" + now.lines.joinToString("\n", transform = ::plain)) })
        now.copy(id = id)
    }

    /** Pages from the future come from a clock that was wrong. */
    fun tidy(now: Long = System.currentTimeMillis()) = drop("picture IS NULL AND (time < ? OR time > ?)", "${oldest(now)}", "${now + DAY_MS}")
    fun forget(id: Long) = forgotten { mark("id = ?", "$id"); drop("id = ?", "$id") }
    /** The app is only known by its [name] on a screenshot. */
    fun forgetApp(app: String, name: String) = forgotten { drop("picture IS NULL AND app = ?", app); drop("picture IS NOT NULL AND label = ?", name) }
    /** These pictures were deleted. */
    fun forgetPictures(pictures: Collection<String>) = change { db -> pictures.forEach { p -> drop("picture = ?", p); db.delete("gone", "picture = ?", arrayOf(p)) } }
    fun forgetAll() = forgotten { mark("1"); drop("1") }
    /** Leaves this screenshot out from now on. */
    fun skip(picture: String) = change { db -> db.execSQL("INSERT OR IGNORE INTO gone VALUES(?)", arrayOf(picture)) }

    private fun mark(which: String, vararg values: String) = change { db -> db.execSQL("INSERT OR IGNORE INTO gone SELECT picture FROM moment WHERE picture IS NOT NULL AND ($which)", values) }
    private fun forgotten(block: () -> Unit) = change { forgets.incrementAndGet(); block() }
    private fun oldest(now: Long = System.currentTimeMillis()) = now - KEEP_DAYS * DAY_MS

    /** The screenshots that are read already, or not to be read. */
    fun pictures(): Set<String> = readableDatabase.rawQuery("SELECT picture FROM moment WHERE picture IS NOT NULL UNION SELECT picture FROM gone", null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
    fun get(id: Long): Moment? = read(readableDatabase.rawQuery("SELECT * FROM moment WHERE id = ?", arrayOf("$id"))).firstOrNull()
    fun size(): Int = number("SELECT count(*) FROM moment")

    /** The newest pages that fit [search]: those with all of its words, or else with most of them. */
    fun find(search: Search, most: Int = 60, today: LocalDate = LocalDate.now()): List<Moment> {
        fun start(daysBack: Int) = today.minusDays(daysBack.toLong()).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val from = search.since?.let(::start) ?: 0
        val to = if (search.since == null || search.until == 0) Long.MAX_VALUE else start(search.until - 1)
        val time = "time >= $from AND time < $to AND (picture IS NOT NULL OR time >= ${oldest()})"
        if (search.words.isEmpty()) return read(readableDatabase.rawQuery("SELECT * FROM moment WHERE $time ORDER BY time DESC LIMIT $most", null))
        fun match(between: String) = read(readableDatabase.rawQuery(
            "SELECT * FROM moment WHERE id IN (SELECT docid FROM words WHERE words MATCH ?) AND $time ORDER BY time DESC LIMIT ${most * 5}",
            arrayOf(search.words.joinToString(between) { "$it*" })))
        return match(" ").ifEmpty {
            if (search.words.size < 2) emptyList() else match(" OR ").map { m ->
                val on = plain("${m.label} ${m.title} ${m.lines.joinToString(" ")}").split(' ').toSet()
                m to search.words.count { w -> on.any { it.startsWith(w) } }
            }.filter { it.second * 2 >= search.words.size }.sortedByDescending { it.second }.map { it.first }
        }.take(most)
    }

    // The words are plain, so there is nothing in them that means something to the search.
    override fun with(words: String, most: Int): List<Moment> =
        read(readableDatabase.rawQuery("SELECT * FROM moment WHERE id IN (SELECT docid FROM words WHERE words MATCH ?) AND (picture IS NOT NULL OR time >= ${oldest()}) ORDER BY time DESC LIMIT $most", arrayOf("\"$words\"")))
    override fun count(words: String): Int = number("SELECT count(*) FROM words WHERE words MATCH ?", "\"$words\"")

    private fun number(sql: String, vararg values: String) = readableDatabase.rawQuery(sql, values).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    private fun drop(which: String, vararg values: String) = change { db ->
        db.execSQL("DELETE FROM words WHERE docid IN (SELECT id FROM moment WHERE $which)", values)
        db.delete("moment", which, values)
        Unit
    }

    private fun <T> change(block: (SQLiteDatabase) -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try { return block(db).also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
    }

    private fun read(cursor: Cursor): List<Moment> = cursor.use { c ->
        fun at(name: String) = c.getColumnIndexOrThrow(name)
        buildList {
            while (c.moveToNext()) add(Moment(c.getLong(at("id")), c.getLong(at("time")), c.getString(at("app")), c.getString(at("label")), c.getString(at("title")),
                c.getString(at("text")).lines().filter { it.isNotEmpty() }, c.getString(at("picture"))))
        }
    }

    companion object {
        const val KEEP_DAYS = 30
        private const val DAY_MS = 86_400_000L
        @Volatile private var one: Memory? = null
        fun of(ctx: Context): Memory = one ?: synchronized(this) { one ?: Memory(ctx.applicationContext).also { one = it } }

        private fun prefs(ctx: Context) = ctx.getSharedPreferences("recall", Context.MODE_PRIVATE)

        /** Whether the user wants pages to be remembered. Off until they turn it on. */
        fun wanted(ctx: Context) = prefs(ctx).getBoolean("on", false)
        fun want(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("on", on).apply()

        /** Whether the user wants their screenshots to be read. The permission alone doesn't say so. */
        fun wantsPictures(ctx: Context) = prefs(ctx).getBoolean("pictures", false)
        fun wantPictures(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("pictures", on).apply()

        fun name(ctx: Context, app: String): String = runCatching { ctx.packageManager.getApplicationInfo(app, 0).loadLabel(ctx.packageManager).toString() }.getOrDefault(app)

        /** Apps the user has left out, by package. */
        fun leftOut(ctx: Context): Set<String> = prefs(ctx).getStringSet("left out", emptySet()).orEmpty().toSet()

        /** Leaves [app] out, together with what was kept of it, or takes it in again. */
        fun leaveOut(ctx: Context, app: String, out: Boolean) {
            prefs(ctx).edit().putStringSet("left out", if (out) leftOut(ctx) + app else leftOut(ctx) - app).apply()
            if (out) of(ctx).forgetApp(app, name(ctx, app))
        }
    }
}
