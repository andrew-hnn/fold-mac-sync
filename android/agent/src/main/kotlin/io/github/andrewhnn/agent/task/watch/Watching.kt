package io.github.andrewhnn.agent.task.watch

/** A running watch, for Agent's own screen. [app] is the app's name, [goal] what the user wants to hear about. */
data class Watching(val id: Int, val app: String, val goal: String, val endsAt: Long, val found: Boolean)
