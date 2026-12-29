package io.github.andrewhnn.agent.mcp

import io.github.andrewhnn.agent.task.Ask
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.concurrent.thread

/** A library stands for a service here. */
class McpTest {
    private val zone = ZoneId.of("Asia/Ho_Chi_Minh")
    // A Sunday.
    private val now = LocalDateTime.of(2026, 12, 27, 9, 0)
    private val any = JSONObject("""{"properties": {"operation": {"type": "string"}, "path_params": {}, "query": {}, "body": {}, "force": {}}, "required": ["operation"]}""")
    private val run = Tool("lib_call", "Runs an operation.", any, reads = false)
    private val find = Tool("lib_find_operations", "Finds operations.", JSONObject("""{"properties": {"query": {}}}"""), reads = false)
    private val tools = listOf(find, run)
    private val page = """
# Everyday requests
Some text with `lib_call`.

## You

**Who is signed in.** Any permission.

```json
{"operation": "GET /v1/members/me"}
```

## Branches

**List branches** (`branches:read`). Filter with `q` (search text), `status`
(`Open`, `Closed` or `Moving`) or `tags`. `app` is `one` unless you send `two`.

```json
{"operation": "GET /v1/branches", "query": {"q": "North", "status": "Open", "page_size": 20}}
```

**A branch's readers** (`readers:read`).

```json
{"operation": "GET /v1/branches/{branch_key}/readers", "path_params": {"branch_key": "<branch key>"}}
```

## Events

**Events in a date range** (`events:read`). Filter with `branch_key` or `user_key`.

```json
{
  "operation": "GET /v1/events",
  "query": {"begin": "2026-12-24T00:00:00+07:00", "end": "2026-12-24T23:59:59+07:00"}
}
```

**Close a branch** (`branches:write`).

```json
{"operation": "DELETE /v1/branches/{branch_key}"}
```
"""
    private val requests = Requests.read(page, tools)
    private val north = "11111111-1111-4111-8111-111111111111"
    private val south = "22222222-2222-4222-8222-222222222222"
    private val me = "33333333-3333-4333-8333-333333333333"

    /** The answers of the model, in order, and what was called. */
    private inner class Try(vararg answers: String, private val reply: (JSONObject) -> String) {
        val calls = mutableListOf<JSONObject>()
        val asked = mutableListOf<String>()
        private val left = answers.toMutableList()
        val lookup = Lookup("Library", tools, requests, "row_key", { _, a -> calls += JSONObject(a.toString()); Reply(reply(a), false) }, Ask { _, s, _ -> asked += s; left.removeAt(0) }, now = now, zone = zone)
    }
    private fun event(name: String, at: String, end: String) = """{"row_key": "$south", "branch_key": "$north", "branch_name": "$name", "starts": "$at", "ends": "$end", "updated_at": "2026-01-01T00:00:00Z", "room": null}"""

    @Test fun readsTheReadyMadeRequests() {
        assertEquals(listOf("Who is signed in", "List branches", "A branch's readers", "Events in a date range"), requests.map { it.title })
        assertEquals(listOf("q", "status", "tags"), requests[1].fields)
        assertEquals(mapOf("status" to listOf("Open", "Closed", "Moving")), requests[1].options)
        assertEquals(listOf("branch_key"), requests[2].fields)
        assertEquals(listOf("begin", "end"), requests[3].times)
        assertEquals(listOf("branch_key", "user_key"), requests[3].fields)
        assertEquals(requests, requests.map { Request.of(JSONObject(it.json().toString())) }.let { again -> if (again.map { it.fields to it.title } == requests.map { it.fields to it.title }) requests else again })
        assertEquals(listOf("skill://a/B.md", "skill://c/D.md"), Requests.pages("Read `skill://a/B.md`, and skill://c/D.md."))
    }

    @Test fun onlyLooks() {
        fun ok(json: String) = Looks.only(run, JSONObject(json))
        assertTrue(ok("""{"operation": "GET /v1/branches", "query": {"q": "a"}}"""))
        for (bad in listOf("""{"operation": "DELETE /v1/branches"}""", """{"operation": "get /v1/x"}""", """{"operation": "GET /v1/x\nDELETE /v1/x"}""", """{"operation": "GET /v1/x?delete=1"}""", """{"operation": "GET /v1/x", "body": {}}""", """{"operation": "GET /v1/x", "force": true}""", """{"query": {}}"""))
            assertEquals(bad, false, ok(bad))
        assertTrue(Looks.only(run.copy(reads = true), JSONObject("""{"q": "x"}""")))
    }

    @Test fun answersAboutTheUsersOwnDay() {
        val t = Try("""{"id": 1}""", """{}""", """{"ids": [1, 2], "answer": "Two events."}""") { a ->
            if (a.getString("operation").endsWith("/me")) """GET /v1/members/me -> 200
{"attributes": {}, "objects": [{"row_key": "$me", "full_name": "Someone"}]}"""
            else """GET /v1/events {"begin": "x"}
{"attributes": {"next_cursor": null}, "objects": [${event("North", "2026-12-27T11:00:00Z", "2026-12-27T12:30:00Z")}, ${event("South", "2026-12-27T13:00:00Z", "2026-12-27T14:00:00Z")}]}"""
        }
        assertEquals("Answer: Sun 27 Dec 18:00 to 19:30, North\nSun 27 Dec 20:00 to 21:00, South", t.lookup.answer("What events do I have today?"))
        assertEquals(listOf("GET /v1/members/me", "GET /v1/events"), t.calls.map { it.getString("operation") })
        val query = t.calls[1].getJSONObject("query")
        assertEquals("2026-12-27T00:00:00+07:00 2026-12-27T23:59:59+07:00 $me", "${query["begin"]} ${query["end"]} ${query["user_key"]}")
        // Neither keys nor empty fields use up the model's room.
        assertTrue(t.asked.last(), north !in t.asked.last() && "room" !in t.asked.last() && "updated" !in t.asked.last())
    }

    @Test fun keepsToTheDayAndTheNextOne() {
        val events = """{"objects": [${event("South", "2026-12-28T13:00:00Z", "2026-12-28T14:00:00Z")}, ${event("Early", "2026-12-27T01:00:00Z", "2026-12-27T01:30:00Z")}, ${event("North", "2026-12-27T11:00:00Z", "2026-12-27T12:30:00Z")}]}"""
        fun answer(goal: String, vararg answers: String) = Try(*answers) { a -> if (a.getString("operation").endsWith("/me")) """{"objects": [{"row_key": "$me", "full_name": "Someone"}]}""" else events }.let { it.lookup.answer(goal) to it }
        // Words such as "next" and "nào" are no name, so nothing is searched for, and code finds the next one.
        for ((goal, words) in listOf("When is my next class in Library?" to "next class", "lớp tiếp theo của tôi trên Library khi nào" to "lớp tiếp theo")) {
            val (said, t) = answer(goal, """{"id": 1}""", """{"branch_key": "$words"}""")
            assertEquals("Answer: Sun 27 Dec 18:00 to 19:30, North", said)
            // The list of branches takes no day, so it isn't offered.
            assertTrue(t.asked[0], "Events in a date range" in t.asked[0] && "List branches" !in t.asked[0])
        }
        // More words are for the model, which gets what is still to come, in order.
        val (said, t) = answer("next class at the south branch", """{"id": 1}""", "{}", """{"ids": [2], "answer": ""}""")
        assertEquals("Answer: Mon 28 Dec 20:00 to 21:00, South", said)
        assertTrue(t.asked.last(), "Early" !in t.asked.last())
        val over = Try("""{"id": 1}""", "{}") { a -> if (a.getString("operation").endsWith("/me")) """{"objects": [{"row_key": "$me", "full_name": "Someone"}]}""" else """{"objects": [${event("Early", "2026-12-27T01:00:00Z", "2026-12-27T01:30:00Z")}]}""" }
        assertEquals("Answer: Nothing is coming up in Library, Sun 27 Dec to Sat 9 Jan.", over.lookup.answer("When is my next class in Library?"))
        // A look-up that needs a name is only offered when the question can have one, and the service's own name is none.
        val some = requests + Request("A branch's events", "", "lib_call", JSONObject("""{"operation": "GET /v1/branches/{branch_key}/events", "query": {"begin": "2026-12-24T00:00:00+07:00", "end": "2026-12-24T23:59:59+07:00"}}"""))
        for ((goal, offered) in listOf("what classes do I have tomorrow in Library" to false, "hôm nay tôi có lớp nào trên Library" to false, "what classes does North have tomorrow" to true)) {
            val asked = mutableListOf<String>()
            val calls = mutableListOf<JSONObject>()
            Lookup("Library", tools, some, "row_key", { _, a -> calls += a; Reply("""{"objects": []}""", false) }, Ask { _, s, _ -> asked += s; if (asked.size == 1) """{"id": 1}""" else """{"branch_key": "Library"}""" }, now = now, zone = zone).answer(goal)
            assertEquals(goal, offered, "A branch's events" in asked[0])
            assertTrue(goal, calls.none { it.has("path_params") || it.optJSONObject("query")?.has("branch_key") == true })
        }
        // When none of those fits, the others are still there. The service sent South first, and a schedule goes by time.
        assertEquals("Answer: Sun 27 Dec 08:00 to 08:30, Early", answer("which branches are open today", """{"id": 0}""", """{"id": 2}""", "{}", """{"ids": [1], "answer": ""}""").first)
    }

    @Test fun readsOnWhenAPageIsShort() {
        fun ask(pages: List<String>, vararg answers: String): Pair<String?, List<String>> {
            val marks = mutableListOf<String>()
            val left = answers.toMutableList()
            return Lookup("Library", tools, requests, "row_key", { _, a -> marks += a.getJSONObject("query").optString("cursor"); Reply(pages[(marks.size - 1).coerceAtMost(pages.lastIndex)], false) },
                Ask { _, _, _ -> left.removeAt(0) }, now = now, zone = zone).answer("which classes are there today") to marks
        }
        fun page(mark: String?, vararg events: String) = """{"attributes": {"next_cursor": ${mark?.let { "\"$it\"" }}}, "objects": [${events.joinToString()}]}"""
        val north = event("North", "2026-12-27T11:00:00Z", "2026-12-27T12:30:00Z")
        assertEquals("Answer: Sun 27 Dec 18:00 to 19:30, North" to listOf("", "a", "b"), ask(listOf(page("a"), page("b"), page(null, north)), """{"id": 1}""", "{}", """{"ids": [1], "answer": ""}"""))
        assertEquals("Answer: Library has nothing for that, Sun 27 Dec." to listOf("", "a"), ask(listOf(page("a"), page(null)), """{"id": 1}""", "{}"))
        // Nothing yet isn't nothing.
        assertTrue(ask(listOf(page("a")), """{"id": 1}""", "{}").let { (said, marks) -> "There is more" in said!! && marks.size == 6 })
    }

    @Test fun knowsTheUserFromTheSignIn() {
        fun part(json: String) = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())
        val token = "${part("{}")}.${part("""{"sub": "$me", "scp": ["events:read"]}""")}.x"
        assertEquals(listOf(me, "", "", ""), listOf(token, "opaque", "a.b.c", "").map(OAuth::subject))
        // The service refuses to show the account.
        fun ask(own: String): Pair<String?, List<JSONObject>> {
            val calls = mutableListOf<JSONObject>()
            val left = mutableListOf("""{"id": 1}""", "{}")
            val said = Lookup("Library", tools, requests, "row_key", { _, a -> calls += JSONObject(a.toString()); if (a.getString("operation").endsWith("/me")) Reply("Not for this app", true) else Reply("""{"objects": []}""", false) },
                Ask { _, _, _ -> left.removeAt(0) }, now = now, zone = zone, me = { own }).answer("do I have events tomorrow")
            return said to calls
        }
        val (said, calls) = ask(OAuth.subject(token))
        assertEquals("Answer: Library has nothing for that, Mon 28 Dec.", said)
        assertEquals(me, calls.last().getJSONObject("query").getString("user_key"))
        assertEquals("Answer: Library doesn't tell Agent which user you are, so I can't look up what is yours.", ask("").first)
    }

    @Test fun findsAKeyByItsName() {
        val t = Try("""{"id": 3}""", """{"branch_key": "north"}""", """{"ids": [1, 2, 3], "answer": ""}""") { a ->
            if (a.getString("operation") == "GET /v1/branches") """{"objects": [{"row_key": "$north", "branch_name": "North", "group_key": "$me"}, {"row_key": "$south", "branch_name": "North East"}]}"""
            else """{"objects": [{"reader_name": "An", "branch_name": "North"}, {"reader_name": "Bình", "branch_name": "North"}, {"reader_name": "Chi", "branch_name": "North"}]}"""
        }
        assertEquals("Answer: 3 in all:\nAn\nBình\nChi", t.lookup.answer("How many readers does North have?"))
        assertEquals(north, t.calls[1].getJSONObject("path_params").getString("branch_key"))
    }

    @Test fun asksWhenAKeyIsOpen() {
        val many = """{"objects": [{"row_key": "$north", "branch_name": "North One"}, {"row_key": "$south", "branch_name": "North Two"}]}"""
        assertEquals("I need you: Which branch do you mean? North One, North Two", Try("""{"id": 3}""", """{"branch_key": "north"}""") { many }.lookup.answer("readers of north"))
        assertEquals("I need you: Which branch do you mean?", Try("""{"id": 3}""", """{}""") { many }.lookup.answer("readers"))
        assertEquals("Answer: I found no branch called \"west\" in Library.", Try("""{"id": 3}""", """{"branch_key": "west"}""") { """{"objects": []}""" }.lookup.answer("readers of west"))
    }

    @Test fun takesNothingThatTheUserDidNotSay() {
        val t = Try("""{"id": 2}""", """{"q": "North", "status": "open", "tags": "new"}""", """{"ids": []}""") { """{"objects": [{"branch_name": "A"}]}""" }
        assertEquals("Answer: I found nothing about that in what Library gave me.", t.lookup.answer("Which branches are open?"))
        assertEquals("""{"page_size":20,"status":"Open"}""", t.calls[0].getJSONObject("query").let { q -> JSONObject().apply { q.keys().asSequence().sorted().forEach { put(it, q.get(it)) } } }.toString())
        assertEquals(null, Try("""{"id": 0}""") { error("no call") }.lookup.answer("Close the branch"))
        assertEquals("Answer: Library has nothing for that, Mon 28 Dec.", Try("""{"id": 1}""", "{}") { """{"objects": []}""" }.lookup.answer("events tomorrow"))
    }

    @Test fun neverRunsAChange() {
        val t = Try { error("no call") }
        assertTrue(t.lookup.run("x", Wanted("lib_call", JSONObject("""{"operation": "DELETE /v1/branches"}"""))).startsWith("Agent only looks"))
        assertTrue(t.lookup.run("x", Wanted("other", JSONObject())).startsWith("Agent only looks"))
    }

    @Test fun learnsWhereTheKeysAre() {
        assertEquals("row_key", Data.own(listOf(JSONObject("""{"row_key": "$me"}"""), JSONObject("""{"row_key": "$north", "group_key": "$me"}"""))))
        assertEquals("", Data.own(listOf(JSONObject("""{"row_key": "$me"}"""))))
        assertEquals("""{"a":"}{"}""", Data.json("""said {"x"} then {"a": "}{"}""").toString())
        assertEquals(null, Data.json("no { data"))
    }

    @Test fun knowsWhichQuestionsAreForIt() {
        assertEquals("branches, readers, events", Topics.of(requests))
        for (goal in listOf("Which branch is open?", "events today", "Ask the library something", "Lớp nào mở?")) assertEquals(goal, true, Topics.fit(goal, "Library", "branches, events, lớp"))
        for (goal in listOf("Turn on dark mode", "eventually", "", "What's up")) assertEquals(goal, false, Topics.fit(goal, "Library", "branches, events, , a"))
    }

    @Test fun onlyAsksToRead() {
        val all = listOf("offline_access", "openid", "events:read", "events:write", "wages:read", "files.readonly", "wages:manage")
        assertEquals(listOf("events:read", "wages:read", "files.readonly"), Scopes.reading(all))
        assertEquals(listOf("events:read"), Scopes.usual(Scopes.reading(all)))
        assertEquals("events:read offline_access", Scopes.ask(all, listOf("events:read")))
    }

    // A home, with its list the way such services write it.
    private fun action(name: String, title: String, fields: String, required: String = "[]") = Tool(name, "$title something.", JSONObject("""{"properties": $fields, "required": $required}"""), reads = false, title)
    private val state = Tool("home__GetState", "Tells what is on.", JSONObject("""{"properties": {"name": {"type": "string"}, "area": {"type": "string"}, "domain": {"anyOf": [{"type": "string"}, {"type": "array"}]}}}"""), reads = true, "Get state")
    private val place = """"name": {"type": "string"}, "area": {"type": "string"}, "domain": {"type": "array", "items": {"type": "string"}}"""
    private val home = listOf(state, action("off", "Turn off", "{$place}"), action("dim", "Set light", """{$place, "brightness": {"type": "integer", "description": "0 to 100"}, "color": {"type": "string"}}"""),
        action("note", "Add to list", """{"item": {"type": "string"}, "list": {"type": "string", "enum": ["Shopping", "Work"]}}""", """["item", "list"]"""), action("any", "Call action", """{"action": {"type": "string"}, "data": {"type": "object"}}"""))
    private val list = JSONObject().put("result", """Live: the things
- names: Đèn bếp, kitchen lamp
  domain: light
  state: 'on'
  areas: Bếp
  attributes:
    brightness_pct: '80'
- names: Cửa chính
  domain: lock
  state: locked
- names: Lamp
  domain: light
  state: 'off'
  areas: A bedroom with a name so long that the list puts the rest of it
    on another line
- names: Bedroom
  domain: sensor
  state: '27.5'
  unit_of_measurement: °C
  device_class: temperature
""").toString()
    private inner class AtHome(vararg answers: String, yes: Boolean = true, private val reply: (Int) -> Reply = { Reply("""{"response_type": "action_done"}""", false) }) {
        val sent = mutableListOf<String>()
        val shown = mutableListOf<String>()
        private val left = answers.toMutableList()
        private val call = { tool: String, a: JSONObject -> if (tool == state.name) Reply(list, false) else { sent += "$tool ${a.keys().asSequence().sorted().joinToString { "$it=${a.get(it)}" }}"; reply(sent.size) } }
        private val ask = Ask { _, s, _ -> asked += s; left.removeAt(0) }
        val asked = mutableListOf<String>()
        val change = Change("Home", home, call, ask, { shown += it; yes })
        val lookup = Lookup("Home", home, Requests.plain(home), "", call, ask, now = now, zone = zone)
    }

    @Test fun changesOnlyWhatTheUserSaw() {
        val t = AtHome("""{"id": 1}""", """{"ids": [1, 2]}""")
        assertEquals("Answer: Done. Turn off: Đèn bếp, Lamp", t.change.make("tắt đèn"))
        assertEquals(listOf("Home: Turn off\nĐèn bếp, Bếp (now on)\nLamp, A bedroom with a name so long that the list puts the rest of it on another line (now off)"), t.shown)
        // Every call names one thing, and never a whole room.
        assertEquals("off area=Bếp, domain=[\"light\"], name=Đèn bếp", t.sent[0])
        assertEquals(2, t.sent.size)
        val no = AtHome("""{"id": 1}""", """{"ids": [1]}""", yes = false)
        assertEquals("Answer: I changed nothing.", no.change.make("tắt đèn bếp"))
        assertEquals(emptyList<String>(), no.sent)
        val dim = AtHome("""{"id": 2}""", """{"ids": [1]}""", """{"brightness": "40%", "color": null}""")
        dim.change.make("dim the kitchen lamp to 40%")
        assertEquals(listOf("dim area=Bếp, brightness=40, domain=[\"light\"], name=Đèn bếp"), dim.sent)
        assertTrue("brightness: 40" in dim.shown[0])
    }

    @Test fun leavesLocksAndUnclearChanges() {
        val lock = AtHome("""{"id": 1}""", """{"ids": [1]}""")
        assertTrue(lock.change.make("mở khóa cửa chính")!!.startsWith("Answer: Agent leaves locks"))
        for (t in listOf(AtHome("""{"id": 0}"""), AtHome("""{"id": 1}""", """{"ids": []}"""), AtHome("""{"id": 2}""", """{"ids": [1]}""", "{}"), AtHome("""{"id": 3}""", """{"item": "milk", "list": "Home"}"""), lock)) {
            if (t !== lock) t.change.make("lamp")
            assertEquals("${t.shown}", 0, t.shown.size + t.sent.size)
        }
        assertEquals(listOf("off", "dim", "note"), Change.offered(home).map { it.name })
        assertEquals(emptyList<Tool>(), Change.offered(tools))
        for (door in listOf("""names: Cổng
  domain: cover""", """names: Main
  domain: cover
  device_class: garage""")) assertEquals(door, true, Thing.read("- $door").single().guarded)
        assertEquals(false, Thing.read("- names: Rèm cửa sổ\n  domain: cover").single().guarded)
    }

    @Test fun neverSendsAChangeTwice() {
        val lost = AtHome("""{"id": 1}""", """{"ids": [1, 2]}""") { if (it == 1) Reply("ok", false) else throw IOException("timeout") }
        assertEquals("Only these worked: Đèn bếp. I don't know whether \"Lamp\" worked: timeout", lost.change.make("turn off the lamps"))
        assertEquals(2, lost.sent.size)
        val refused = AtHome("""{"id": 1}""", """{"ids": [1]}""") { Reply("""{"response_type": "error", "speech": {"plain": {"speech": "No."}}}""", false) }
        assertEquals("Home refused \"Đèn bếp\". No.", refused.change.make("turn off the kitchen lamp"))
    }

    @Test fun readsAHome() {
        val t = AtHome("""{"id": 1}""", """{"ids": [1], "answer": "It is 27.5 °C in the bedroom."}""")
        assertEquals("Answer: It is 27.5 °C in the bedroom.", t.lookup.answer("nhiệt độ phòng ngủ"))
        // What the question is about comes first.
        assertTrue(t.asked.last(), "L1: names: Bedroom" in t.asked.last())
        val words = Topics.things(Thing.read(list))
        assertTrue(words, listOf("light", "đèn", "temperature", "nhiệt độ", "Bếp").all { it in words.split(", ") })
        for ((goal, question) in listOf("Is the lamp on?" to true, "đèn bếp đang bật không" to true, "Turn off the lamp" to false, "tắt đèn bếp" to false)) assertEquals(goal, question, Change.question(goal))
    }

    @Test fun geminiGetsNoNamesAndNoResults() {
        val names = Names("Which events does Lan Anh have at bến xe with 0912 345 678 on Monday?") { _, _, _ -> """{"names": ["bến xe"]}""" }
        assertTrue(names.sure)
        assertTrue(names.hidden, listOf("Lan", "Anh", "bến", "0912").none { it in names.hidden } && "Monday" in names.hidden && names.hidden.startsWith("Which"))
        assertEquals(false, Names("x") { _, _, _ -> "no" }.sure)
        val finder = Finder(tools) { name, _ -> Reply("$name says GET /v1/events", false) }
        assertEquals(listOf("lib_find_operations", "look_up"), finder.list().objects().map { it.getString("name") })
        assertEquals("lib_find_operations says GET /v1/events", finder.call("lib_find_operations", JSONObject()))
        assertTrue(finder.call("lib_call", JSONObject("""{"operation": "GET /v1/events"}""")).startsWith("There is no tool"))
        assertTrue(finder.call("look_up", JSONObject("""{"tool": "lib_call", "arguments": {"operation": "POST /v1/events"}}""")).startsWith("Only look-ups"))
        assertEquals(null, finder.wanted)
        finder.call("look_up", JSONObject().put("tool", "lib_call").put("arguments", JSONObject("""{"operation": "GET /v1/events", "query": {"user_key": "NAME1"}}""")))
        assertTrue(names.restore(finder.wanted!!).arguments.getJSONObject("query").getString("user_key").let { it.isNotEmpty() && !it.startsWith("NAME") })
    }

    /** Answers each request with what [answer] makes of its first line, headers and body: a status, headers and a body. */
    private class Web(private val answer: (String, Map<String, String>, String) -> Triple<Int, String, String>) : AutoCloseable {
        private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val at = "http://127.0.0.1:${socket.localPort}"
        init { thread(isDaemon = true) { while (!socket.isClosed) runCatching { socket.accept().use(::serve) } } }
        private fun serve(s: Socket) {
            val input = s.getInputStream().buffered()
            fun line() = StringBuilder().also { while (true) { val c = input.read(); if (c < 0 || c == 10) break; if (c != 13) it.append(c.toChar()) } }.toString()
            val first = line()
            val headers = generateSequence { line().ifEmpty { null } }.associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
            val body = ByteArray(headers["content-length"]?.toInt() ?: 0).also { var n = 0; while (n < it.size) n += input.read(it, n, it.size - n) }.decodeToString()
            val (status, more, text) = answer(first, headers, body)
            s.getOutputStream().write("HTTP/1.1 $status X\r\n${more}Content-Length: ${text.toByteArray().size}\r\nConnection: close\r\n\r\n$text".toByteArray())
        }
        override fun close() = socket.close()
    }
    private val json = "Content-Type: application/json\r\n"

    @Test fun talksToServersOldAndNew() {
        Web { _, headers, body ->
            val m = JSONObject(body)
            assertEquals("Bearer t", headers["authorization"])
            fun result(o: String) = """{"jsonrpc": "2.0", "id": ${m.opt("id")}, "result": $o}"""
            when (m.getString("method")) {
                "initialize" -> Triple(200, json + "Mcp-Session-Id: s1\r\n", result("""{"protocolVersion": "2025-03-26", "instructions": "hi"}"""))
                "notifications/initialized" -> { assertEquals("s1 2025-03-26", "${headers["mcp-session-id"]} ${headers["mcp-protocol-version"]}"); Triple(202, "", "") }
                "tools/list" -> if (m.getJSONObject("params").has("cursor")) Triple(200, json, result("""{"tools": [{"name": "b", "annotations": {"readOnlyHint": true}}], "nextCursor": null}"""))
                    else Triple(200, json, result("""{"tools": [{"name": "a"}], "nextCursor": "2"}"""))
                else -> Triple(200, "Content-Type: text/event-stream\r\n", "event: message\ndata: {\"jsonrpc\": \"2.0\", \"method\": \"notifications/progress\"}\n\ndata: ${result("""{"content": [{"type": "text", "text": "ok"}]}""")}\n\n")
            }
        }.use { web ->
            val client = McpClient(web.at) { "t" }.apply { start() }
            assertEquals("hi", client.instructions)
            assertEquals(listOf("a" to false, "b" to true), client.tools().map { it.name to it.reads })
            assertEquals(Reply("ok", false), client.call("a", JSONObject()))
        }
        Web { _, headers, body ->
            val m = JSONObject(body)
            if (m.getString("method") == "initialize") Triple(400, json, "{}")
            else {
                val meta = m.getJSONObject("params").getJSONObject("_meta")
                assertEquals("2026-07-28 2026-07-28 ${m.getString("method")}", "${headers["mcp-protocol-version"]} ${meta.getString("io.modelcontextprotocol/protocolVersion")} ${headers["mcp-method"]}")
                Triple(200, json, """{"id": ${m.get("id")}, "result": {"resultType": "complete", "tools": [{"name": "c"}]}}""")
            }
        }.use { web -> assertEquals(listOf("c"), McpClient(web.at).apply { start() }.tools().map { it.name }) }
    }

    @Test fun saysWhoItIs() {
        lateinit var at: String
        var page = "{}"
        var registered = 0
        Web { first, _, _ ->
            when (first.split(' ')[1]) {
                "/me" -> Triple(200, json, page)
                "/register" -> { registered++; Triple(201, json, """{"client_id": "agent-1"}""") }
                else -> Triple(404, "", "")
            }
        }.use { web ->
            at = web.at
            val door = Door(at, "$at/auth", "$at/token", "$at/register", emptyList(), at, false, documents = true)
            fun client(door: Door, typed: String = "", registered: String = "") = OAuth.client(door, typed, registered, "", "$at/me")
            // The page isn't Agent's yet, so registering is what is left.
            assertEquals("agent-1", client(door))
            page = JSONObject().put("client_id", "$at/me").put("redirect_uris", JSONArray().put(OAuth.BACK)).toString()
            assertEquals("$at/me", client(door, registered = "agent-0"))
            assertEquals("mine", client(door, typed = "mine"))
            assertEquals("agent-0", client(door.copy(documents = false), registered = "agent-0"))
            assertEquals(null, client(door.copy(documents = false, register = null)))
            assertEquals(1, registered)
        }
    }

    @Test fun itsPageMatches() {
        val page = JSONObject(listOf("web/client.json", "android/agent/web/client.json").map(::File).first { it.exists() }.readText())
        assertEquals(OAuth.ME, page.getString("client_id"))
        assertEquals(OAuth.BACK, page.getJSONArray("redirect_uris").getString(0))
    }

    @Test fun signsIn() {
        lateinit var at: String
        var other = false
        val forms = mutableListOf<Map<String, String>>()
        Web { first, _, body ->
            when (val path = first.split(' ')[1]) {
                "/mcp" -> Triple(401, "WWW-Authenticate: Bearer resource_metadata=\"$at/about\"\r\n", "")
                "/about" -> Triple(200, json, JSONObject().put("resource", if (other) "https://bank.example" else at).put("authorization_servers", JSONArray().put(at)).toString())
                "/.well-known/oauth-authorization-server" -> Triple(200, json, JSONObject().put("issuer", at).put("authorization_endpoint", "$at/auth").put("token_endpoint", "$at/token").put("registration_endpoint", "$at/register")
                    .put("code_challenge_methods_supported", JSONArray().put("S256")).put("scopes_supported", JSONArray().put("events:read").put("events:write")).toString())
                "/register" -> { assertEquals(OAuth.BACK, JSONObject(body).getJSONArray("redirect_uris").getString(0)); Triple(201, json, """{"client_id": "agent-1"}""") }
                "/token" -> { forms += body.split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
                    if (forms.last()["refresh_token"] == "old") Triple(400, json, """{"error": "invalid_grant"}""") else Triple(200, json, """{"access_token": "a${forms.size}", "refresh_token": "r${forms.size}", "expires_in": 900}""") }
                else -> Triple(404, "", path)
            }
        }.use { web ->
            at = web.at
            val refused = runCatching { McpClient("$at/mcp").start() }.exceptionOrNull() as SignInNeeded
            val door = OAuth.door("$at/mcp", refused.metadata)
            assertEquals(listOf("events:read", "events:write"), door.scopes)
            val client = OAuth.register(door, "events:read")
            val attempt = OAuth.Try(door, client, "events:read")
            val asked = attempt.page.substringAfter('?').split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            assertEquals("S256 agent-1 $at events:read", "${asked["code_challenge_method"]} ${asked["client_id"]} ${asked["resource"]} ${asked["scope"]}")
            OAuth.listen().use { socket ->
                fun knock(query: String) = Socket("127.0.0.1", OAuth.PORT).use { s -> s.getOutputStream().write("GET /callback?$query HTTP/1.1\r\n\r\n".toByteArray()); s.getInputStream().bufferedReader().readLine() }
                val seen = mutableListOf<String?>()
                val browser = thread { seen += knock("code=evil&state=wrong"); seen += knock("code=c&state=${asked["state"]}&iss=https://evil.example"); seen += knock("code=c1&state=${asked["state"]}") }
                val tokens = attempt.finish(socket, System.currentTimeMillis() + 20_000)
                browser.join()
                assertEquals("a1 r1", "${tokens.access} ${tokens.refresh}")
                assertEquals(listOf(false, false, true), seen.map { "200" in it.orEmpty() })
            }
            assertEquals("c1", forms[0]["code"])
            assertTrue(forms[0]["code_verifier"]!!.length >= 43)
            assertEquals("a2", OAuth.renew(door.token, client, door.resource, "r1")?.access)
            assertEquals(null, OAuth.renew(door.token, client, door.resource, "old"))
            other = true
            assertTrue(runCatching { OAuth.door("$at/mcp", refused.metadata) }.exceptionOrNull() is IOException)
            assertTrue(runCatching { OAuth.safe("http://example.com") }.isFailure)
        }
    }

    @Test fun doorsByAnyKind() {
        fun guarded(name: String, domain: String) = Thing.read("- names: $name\n  domain: $domain").single().guarded
        for (name in listOf("Cổng chính", "Front Door Lock", "Open gate", "Khoá cửa")) for (domain in listOf("switch", "script", "button")) assertEquals("$name $domain", true, guarded(name, domain))
        for ((name, domain) in listOf("Garage light" to "switch", "Front door" to "light", "Clock" to "switch", "Rèm cửa sổ" to "cover", "Blocks" to "scene")) assertEquals(name, false, guarded(name, domain))
        assertEquals(true, Thing.opens("unlock_front_door"))
    }

    @Test fun toolsThatChanged() {
        fun tool(name: String, reads: Boolean, fields: String = "{}") = Tool(name, "", JSONObject("{\"properties\": $fields}"), reads)
        val before = listOf(tool("get", true), tool("set", false))
        assertEquals(true, Tool.same(before, listOf(tool("get", true, """{"new": {}}"""), tool("set", false)), "get"))
        assertEquals(false, Tool.same(before, listOf(tool("get", false)), "get"))
        assertEquals(false, Tool.same(before, listOf(tool("get", true)), "set"))
        assertEquals(false, Tool.same(before, listOf(tool("set", false, """{"all": {}}""")), "set"))
    }

    @Test fun namesInAnySpelling() {
        val names = Names("how many lessons did linh miss") { _, _, _ -> """{"names": ["Linh"]}""" }
        assertEquals("how many lessons did NAME1 miss", names.hidden)
        assertEquals(true, names.sure)
        assertEquals(false, Names("how many lessons did linh miss") { _, _, _ -> """{"names": ["Lan"]}""" }.sure)
        assertEquals("NAME1 has how many lessons left", Names("Linh has how many lessons left") { _, _, _ -> """{"names": []}""" }.hidden)
        assertEquals("Show NAME1 for today", Names("Show Linh for today") { _, _, _ -> """{"names": []}""" }.hidden)
    }
}
