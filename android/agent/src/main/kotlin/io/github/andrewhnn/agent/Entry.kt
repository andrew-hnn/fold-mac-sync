package io.github.andrewhnn.agent

import io.github.andrewhnn.agent.task.Option
import io.github.andrewhnn.agent.task.Outcome
import io.github.andrewhnn.agent.task.Route
import io.github.andrewhnn.agent.task.Work
import org.json.JSONArray
import org.json.JSONObject

/** Something Agent did, as the list on its first page keeps it. [time] is when it ended, and also its id. */
data class Entry(val time: Long, val work: Work) {
    fun json(): JSONObject = JSONObject().put("time", time).put("goal", work.goal).put("app", work.app).put("route", work.route.name)
        .put("steps", JSONArray(work.steps)).put("plan", JSONArray(work.plan)).put("at", work.at).put("trail", work.trail).put("local", work.local)
        .put("options", JSONArray(work.options.map { JSONObject().put("name", it.name).put("detail", it.detail).put("chosen", it.chosen).put("pick", it.pick) }))
        .put("text", work.outcome?.text.orEmpty()).put("markdown", work.markdown)
        .put("button", (work.outcome as? Outcome.HandOff)?.button.orEmpty())
        .put("end", when (work.outcome) {
            is Outcome.Answer -> "answer"
            is Outcome.HandOff -> "handoff"
            is Outcome.Question -> "question"
            is Outcome.Failed, null -> "failed"
        })

    companion object {
        fun of(o: JSONObject): Entry {
            fun words(name: String) = o.getJSONArray(name).let { a -> List(a.length()) { a.getString(it) } }
            val options = o.getJSONArray("options")
            val text = o.getString("text")
            return Entry(o.getLong("time"), Work(
                goal = o.getString("goal"), app = o.getString("app"), route = Route.valueOf(o.getString("route")),
                steps = words("steps"), plan = words("plan"), at = o.getInt("at"),
                options = List(options.length()) { i -> options.getJSONObject(i).run { Option(getString("name"), getString("detail"), getBoolean("chosen"), optString("pick")) } },
                outcome = when (o.getString("end")) {
                    "answer" -> Outcome.Answer(text)
                    "handoff" -> Outcome.HandOff(text, o.getString("button"))
                    "question" -> Outcome.Question(text)
                    else -> Outcome.Failed(text)
                },
                // Entries from before this was kept lack it.
                markdown = o.optBoolean("markdown"),
                trail = o.optString("trail"),
                local = o.optBoolean("local"),
            ))
        }
    }
}
