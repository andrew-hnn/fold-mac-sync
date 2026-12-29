package io.github.andrewhnn.agent

import org.json.JSONObject

/** Gemma's answer to a spoken command. [command] is null when Agent can't carry it out yet. */
class Reply(val heard: String, val action: String, val command: Command?) {
    companion object {
        /** Reads the JSON Gemma was asked for; null when it is broken. [apps] are the installed app names. */
        fun parse(text: String, apps: Collection<String>): Reply? {
            val json = runCatching { JSONObject(text.substring(text.indexOf('{'), text.lastIndexOf('}') + 1)) }.getOrNull() ?: return null
            val heard = json.optString("heard")
            val action = json.optString("action")
            // The fixed patterns read what Gemma heard more reliably than Gemma fills in the details.
            return Reply(heard, action, Commands.match(heard, apps) ?: command(action, json.opt("args"), heard, apps))
        }

        private fun command(action: String, args: Any?, heard: String, apps: Collection<String>): Command? {
            // Gemma often gives the detail itself instead of an object.
            fun arg(name: String) = (if (args is JSONObject) args.optString(name) else args?.toString().orEmpty()).trim()
            return when (action) {
                "open_app" -> Commands.app(arg("app"), apps)?.let { Command.OpenApp(it) }
                "set_timer" ->
                    if (args is JSONObject) (args.optInt("minutes") * 60 + args.optInt("seconds")).takeIf { it in 1..86_400 }?.let { Command.Timer(it) }
                    else Commands.match("set a timer for ${arg("")}", apps) as? Command.Timer
                "set_alarm" -> (Commands.match("set an alarm for ${arg("time")}", apps) as? Command.Alarm)
                    ?.copy(tomorrow = Regex("(?i)\\b(mai|tomorrow)\\b").containsMatchIn("$heard $args"))
                "call" -> arg("name").takeIf { it.isNotEmpty() }?.let { Command.Call(it) }
                else -> null
            }
        }
    }
}
