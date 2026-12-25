package io.github.andrewhnn.agent.task

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class FunctionRouteTest {
    private val clock = "com.sec.android.app.clockpackage"
    private val ids = "$clock.crossappactions#AlarmCrossAppActions_"
    private val ran = mutableListOf<String>()
    private val functions = Functions("""[{"app":"$clock","id":"${ids}createAlarm","schema":"createAlarm","parameters":[]},{"app":"$clock","id":"${ids}deleteAlarms","parameters":[]},
        {"app":"$clock","id":"${ids}updateAlarm","parameters":[]},{"app":"$clock","id":"${ids}findAlarms","parameters":[]}]""") { _, id, _ -> ran += id.substringAfter('_'); output }
    private var output = """{"androidAppfunctionsReturnValue":[{"time":["07:00"]}]}"""
    private var yes = true
    private val worked = mutableListOf<Boolean>()
    private val trust = FunctionMatch.trust(0, 0)
    private var needs = mutableMapOf<String, String>()
    private val learned = object : Learned {
        override fun trust(function: Fn) = if (function.name == "findAlarms") 1.0 else trust
        override fun ran(function: Fn, worked: Boolean) { this@FunctionRouteTest.worked += worked }
        override fun needs(function: Fn) = needs[function.name].orEmpty()
        override fun needs(function: Fn, argument: String) { needs[function.name] = argument }
    }

    private fun route(goal: String, id: Int = 0, answer: String = "At 7") = runBlocking {
        FunctionRoute(functions, { rules, _, _ -> if ("Decide how" in rules) "{\"id\":$id}" else if ("Answer a request" in rules) "{\"ids\":${if (answer.isEmpty()) "[]" else "[1]"},\"answer\":\"$answer\"}" else "{\"x\":1}" }, { yes }, {}, learned)
            .run(goal, clock) { "Clock" }
    }

    @Test fun runsWhatIsAllowed() {
        assertEquals("Done with Clock: create alarm.", route("set an alarm", 1))
        // Deleting isn't offered, and a change needs a yes.
        yes = false
        assertEquals("Done. I didn't run it.", route("turn off my alarm", 1))
        yes = true
        assertEquals("Done with Clock: update alarm.", route("turn off my alarm", 1))
        // Sure enough to run without the first question.
        assertEquals("Done: At 7", route("what's my next alarm"))
        assertEquals(listOf(true, true, true), worked)
        assertEquals(listOf("createAlarm", "updateAlarm", "findAlarms"), ran)
        assertEquals(null, route("turn off my alarm", 0))
    }

    @Test fun looksAtTheScreenWhenAFunctionGivesNoAnswer() {
        assertEquals(null, route("what's my next alarm", answer = ""))
        assertEquals(listOf(false), worked)
        // An empty list is an answer, and an answer in another form isn't.
        output = """{ "androidAppfunctionsReturnValue": [] }"""
        assertEquals("Done: Clock has no alarms for that.", route("what's my next alarm"))
        output = "{}"
        assertEquals(null, route("what's my next alarm"))
        assertEquals(listOf(false, true, false), worked)
    }

    @Test fun writesWhatComesBackAsLines() {
        // The JSON library of the tests keeps no order.
        fun lines(output: String) = FunctionRoute.lines(output).lines().map { it.split(", ").toSet() }
        assertEquals(listOf(setOf("time: 07:05", "dayPattern: 2026-12-25 (Friday)", "alarmStatus: SCHEDULED"), setOf("time: 06:00", "alarmStatus: DISMISSED")),
            lines("""{"androidAppfunctionsReturnValue":[{"time":[{"hours":[7],"minutes":[5]}],"dayPattern":["2026-12-25"],"alarmStatus":["SCHEDULED"],"label":[""]},{"time":{"hours":6},"alarmStatus":"DISMISSED"}]}"""))
        assertEquals(listOf(setOf("name: Plan", "tags: a / b")), lines("""{"androidAppfunctionsReturnValue":[{"name":"Plan","tags":["a","b"],"size":null}]}"""))
        assertEquals("", FunctionRoute.lines("""{"androidAppfunctionsReturnValue":[]}"""))
        assertEquals("", FunctionRoute.lines("{}"))
    }

    @Test fun asksForAllAlarms() {
        var asked = ""
        val all = Functions("""[{"app":"$clock","id":"${ids}findAlarms","schema":"findAlarms","parameters":[]}]""") { _, _, arguments -> asked = arguments; output }
        runBlocking { FunctionRoute(all, { rules, _, _ -> if ("Answer a request" in rules) "{\"ids\":[1],\"answer\":\"x\"}" else """{"findAlarmsParams":{"alarmStatus":"SCHEDULED"}}""" }, { true }, {}, learned).run("my alarms", clock) { "Clock" } }
        assertEquals("""{"findAlarmsParams":{"alarmStatus":"SCHEDULED","maxCount":100}}""", asked)
    }

    /** What Samsung's clock does: it doesn't list what a function takes, and says so when it is called. */
    @Test fun triesTheNextFunctionAndRemembersWhatOneNeeds() {
        val asked = mutableListOf<String>()
        val timers = "$clock.crossappactions#TimerCrossAppFunctions_"
        val both = Functions(listOf("getTimers", "findTimers", "createTimer").joinToString(",", "[", "]") { """{"app":"$clock","id":"$timers$it","schema":"$it","parameters":[]}""" }) { _, id, _ ->
            ran += id.substringAfter('_')
            check("getTimers" !in id) { "AppFunctionException: Parameter [timerIds] cannot be null (code 1001)" }
            """{"androidAppfunctionsReturnValue":[{"remainingDurationMillis":[2996827],"label":["tea"]}]}"""
        }
        // The wrong one first, as long as it is offered.
        val ask = Ask { rules, situation, _ -> if ("Decide how" in rules) "{\"id\":1}".also { asked += situation } else if ("Answer a request" in rules) "{\"ids\":[1],\"answer\":\"about 80 min\"}" else "{}" }
        fun run() = runBlocking { FunctionRoute(both, ask, { true }, {}, learned).run("my timers", clock) { "Clock" } }
        val answer = run().orEmpty()
        // A made-up number, so the data itself is the answer.
        assertEquals(setOf("Done: remainingDuration: 49 min 56 s", "label: tea"), answer.split(", ").toSet().map { it.removePrefix("Done: ").let { t -> if (t.startsWith("remaining")) "Done: $t" else t } }.toSet())
        assertEquals(listOf("getTimers", "findTimers"), ran)
        assertEquals("timerIds", needs["getTimers"])
        // Nothing that changes something is tried after a look-up.
        assertEquals(false, "createTimer" in asked[1])
        ran.clear()
        run()
        assertEquals(listOf("findTimers"), ran)
        assertEquals(listOf(true, true), worked)
    }

    @Test fun takesNumbersOnlyFromTheLinesOfTheAnswer() {
        output = """{"androidAppfunctionsReturnValue":[{"note":"on 28"},{"note":"off 16"}]}"""
        assertEquals("Done: note: on 28", route("what's my next alarm", answer = "on 16"))
    }

    @Test fun worksOutDaysAndTimes() {
        val friday = java.time.LocalDateTime.of(2026, 12, 25, 16, 0)
        assertEquals("days: MONDAY (28 December) / FRIDAY (today, and 1 January)", FunctionRoute.lines("""{"androidAppfunctionsReturnValue":[{"days":["MONDAY","FRIDAY"]}]}""", friday))
        assertEquals("duration: 1 h 30 min", FunctionRoute.lines("""{"androidAppfunctionsReturnValue":[{"durationMillis":5400000}]}""", friday))
    }

    @Test fun leavesOtherAppsToTheirScreens() = runBlocking {
        assertEquals(null, FunctionRoute(functions, { _, _, _ -> error("no question needed") }, { true }, {}).run("my alarms", "com.grab") { it })
    }

    @Test fun saysWhenSomethingRepeats() {
        fun said(rule: String) = FunctionRoute.lines("""{"time":"06:00","dayPattern":{"recurrencePattern":"RRULE:$rule"}}""", java.time.LocalDateTime.of(2026, 12, 25, 22, 0))
        assertEquals(true, "dayPattern: every Monday, Tuesday (next Monday 28 December)" in said("FREQ=WEEKLY;COUNT=-1;INTERVAL=1;BYDAY=MO,TU"))
        assertEquals(true, "dayPattern: every day" in said("FREQ=DAILY"))
    }
}
