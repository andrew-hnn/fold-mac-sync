package io.github.andrewhnn.agent.recall

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.time.LocalDate
import java.time.ZoneId

/**
 * What was on the screen, in a database in Agent's own folder. It has no way out of the phone: Agent isn't part of Android's backup,
 * and neither Gemini nor a log gets any of it. Pages go after [KEEP_DAYS] days, screenshots when the user deletes the picture.
 */
class Memory private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "memory.db", null, 1), Earlier {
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
    }

    override fun onUpgrade(db: SQLiteDatabase, from: Int, to: Int) {}

    /** Keeps [m], as one with the page before when the user is still on it. Null when that page had all of it already. */
    fun keep(m: Moment): Moment? = change { db ->
        val before = if (m.picture != null) null else read(db.rawQuery("SELECT * FROM moment WHERE picture IS NULL AND app = ? ORDER BY time DESC LIMIT 1", arrayOf(m.app))).firstOrNull()
        val now = if (before != null && m.continues(before)) m.after(before) else m
        if (now.id != 0L && now.lines == before?.lines) return@change null
        val row = ContentValues().apply {
            put("time", now.time); put("app", now.app); put("label", now.label); put("title", now.title); put("text", now.lines.joinToString("\n")); put("picture", now.picture)
        }
        val id = if (now.id != 0L) now.id.also { db.update("moment", row, "id = ?", arrayOf("$it")) } else db.insertWithOnConflict("moment", null, row, SQLiteDatabase.CONFLICT_IGNORE)
        if (id < 0) return@change null
        db.delete("words", "docid = ?", arrayOf("$id"))
        db.insertOrThrow("words", null, ContentValues().apply { put("docid", id); put("text", plain("${now.label} ${now.title}") + "\n" + now.lines.joinToString("\n", transform = ::plain)) })
        now.copy(id = id)
    }

    fun tidy(now: Long = System.currentTimeMillis()) = drop("picture IS NULL AND time < ?", "${now - KEEP_DAYS * 86_400_000L}")
    fun forget(id: Long) = drop("id = ?", "$id")
    fun forgetApp(app: String) = drop("picture IS NULL AND app = ?", app)
    fun forgetPictures(pictures: Collection<String>) = change { pictures.forEach { p -> drop("picture = ?", p) } }
    fun forgetAll() = drop("1")

    fun pictures(): Set<String> = readableDatabase.rawQuery("SELECT picture FROM moment WHERE picture IS NOT NULL", null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
    fun get(id: Long): Moment? = read(readableDatabase.rawQuery("SELECT * FROM moment WHERE id = ?", arrayOf("$id"))).firstOrNull()
    fun size(): Int = number("SELECT count(*) FROM moment")

    /** The newest pages that fit [search]: those with all of its words, or else with most of them. */
    fun find(search: Search, most: Int = 60, today: LocalDate = LocalDate.now()): List<Moment> {
        fun start(daysBack: Int) = today.minusDays(daysBack.toLong()).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val from = search.since?.let(::start) ?: 0
        // "Last week" ends where this one begins.
        val to = if (search.since == null || search.until == 0) Long.MAX_VALUE else start(if (search.since == search.until) search.until - 1 else search.until)
        val time = "time >= $from AND time < $to"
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
        read(readableDatabase.rawQuery("SELECT * FROM moment WHERE id IN (SELECT docid FROM words WHERE words MATCH ?) ORDER BY time DESC LIMIT $most", arrayOf("\"$words\"")))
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
        @Volatile private var one: Memory? = null
        fun of(ctx: Context): Memory = one ?: synchronized(this) { one ?: Memory(ctx.applicationContext).also { one = it } }

        private fun prefs(ctx: Context) = ctx.getSharedPreferences("recall", Context.MODE_PRIVATE)

        /** Whether the user wants pages to be remembered. Off until they turn it on. */
        fun wanted(ctx: Context) = prefs(ctx).getBoolean("on", false)
        fun want(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("on", on).apply()

        /** Apps the user has left out, by package. */
        fun leftOut(ctx: Context): Set<String> = prefs(ctx).getStringSet("left out", emptySet()).orEmpty().toSet()

        /** Leaves [app] out, together with what was kept of it, or takes it in again. */
        fun leaveOut(ctx: Context, app: String, out: Boolean) {
            prefs(ctx).edit().putStringSet("left out", if (out) leftOut(ctx) + app else leftOut(ctx) - app).apply()
            if (out) of(ctx).forgetApp(app)
        }
    }
}
