package io.github.andrewhnn.agent.call

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Note
import android.provider.ContactsContract.CommonDataKinds.Organization
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.PhoneLookup
import android.util.Log
import io.github.andrewhnn.agent.Calendar
import io.github.andrewhnn.agent.recall.Memory
import io.github.andrewhnn.agent.recall.plain
import io.github.andrewhnn.agent.task.Agenda
import java.time.LocalDate

/** Reads what the phone has about a number: the contact, the calendar, the call history and the memory of the screen. Each only when the user allowed it. */
object Caller {
    /** What the card shows: who it is, and the facts. */
    data class Found(val title: String, val company: String, val facts: List<Fact>)

    fun look(ctx: Context, said: String, now: Long = System.currentTimeMillis()): Found? {
        val number = Number.of(said) ?: return null
        // One part that can't be read doesn't take the others away.
        val person = tried("contact") { person(ctx, said) } ?: Person()
        val today = LocalDate.now()
        val events = tried("calendar") { if (!Calendar.allowed(ctx) || person.name.isEmpty()) null else Calendar.events(ctx, Agenda.Days(today, today.plusDays(DAYS), false), person.emails) }.orEmpty()
        val calls = tried("calls") { calls(ctx, said) }.orEmpty()
        val pages = tried("memory") { pages(ctx, number, person.name) }.orEmpty()
        val facts = Brief.facts(person, number, events, calls, pages, now)
        return if (facts.isEmpty()) null else Found(person.name.ifEmpty { if (person.shared) "Shared by several contacts" else "Not in your contacts" }, person.company, facts)
    }

    private fun <T> tried(what: String, read: () -> T?): T? = try { read() } catch (e: RuntimeException) {
        // The kind of error only: its message could hold the number.
        Log.w(TAG, "No $what: ${e.javaClass.simpleName}")
        null
    }

    private fun has(ctx: Context, permission: String) = ctx.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun person(ctx: Context, said: String): Person? {
        if (!has(ctx, Manifest.permission.READ_CONTACTS)) return null
        val people = linkedMapOf<Long, String>()
        ctx.contentResolver.query(Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(said)), arrayOf(PhoneLookup.CONTACT_ID, PhoneLookup.DISPLAY_NAME), null, null, null)?.use { c ->
            while (c.moveToNext()) people[c.getLong(0)] = c.getString(1).orEmpty().trim()
        }
        // A number that several people share doesn't say who calls.
        if (people.size > 1) return Person(shared = true)
        val (id, name) = people.entries.firstOrNull() ?: return null
        var company = ""
        var note = ""
        val emails = mutableSetOf<String>()
        ctx.contentResolver.query(Data.CONTENT_URI, arrayOf(Data.MIMETYPE, Data.DATA1), "${Data.CONTACT_ID} = ? AND ${Data.MIMETYPE} IN (?, ?, ?)",
            arrayOf("$id", Note.CONTENT_ITEM_TYPE, Organization.CONTENT_ITEM_TYPE, Email.CONTENT_ITEM_TYPE), null)?.use { c ->
            while (c.moveToNext()) {
                val value = c.getString(1)?.trim().orEmpty()
                if (value.isNotEmpty()) when (c.getString(0)) {
                    Note.CONTENT_ITEM_TYPE -> note = if (note.isEmpty()) value else "$note\n$value"
                    Organization.CONTENT_ITEM_TYPE -> if (company.isEmpty()) company = value
                    Email.CONTENT_ITEM_TYPE -> emails += value.lowercase()
                }
            }
        }
        return Person(name, company, note, emails)
    }

    private fun calls(ctx: Context, said: String): List<PastCall> {
        if (!has(ctx, Manifest.permission.READ_CALL_LOG)) return emptyList()
        val columns = arrayOf(CallLog.Calls.DATE, CallLog.Calls.TYPE, CallLog.Calls.DURATION)
        return ctx.contentResolver.query(Uri.withAppendedPath(CallLog.Calls.CONTENT_FILTER_URI, Uri.encode(said)), columns, null, null, "${CallLog.Calls.DATE} DESC")?.use { c ->
            buildList {
                while (c.moveToNext() && size < 30) add(PastCall(c.getLong(0), when (c.getInt(1)) {
                    CallLog.Calls.INCOMING_TYPE -> PastCall.Kind.IN
                    CallLog.Calls.OUTGOING_TYPE -> PastCall.Kind.OUT
                    CallLog.Calls.MISSED_TYPE -> PastCall.Kind.MISSED
                    else -> PastCall.Kind.OTHER
                }, c.getLong(2)))
            }
        }.orEmpty()
    }

    /** Pages with the number or the name, as long as the user has the memory on. */
    private fun pages(ctx: Context, number: Number, name: String) = if (!Memory.wanted(ctx)) emptyList() else {
        val memory = Memory.of(ctx)
        val out = Memory.leftOut(ctx)
        val words = number.words() + listOf(plain(name)).filter { it.length >= 2 }
        words.flatMap { memory.with(it, PAGES) }.distinctBy { it.id }.filter { it.app !in out }
    }

    private const val TAG = "AgentCall"
    private const val DAYS = 14L
    private const val PAGES = 20
}
