package io.github.andrewhnn.agent.task

import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections

/** How far Agent may go with an app function on its own. */
enum class Level { READ, UNDOABLE, CONFIRM, BLOCKED }

/** One function of one app, by the exact package and id the phone lists. */
data class Fn(val app: String, val id: String) {
    /** The id without its service or class. */
    val name get() = id.substringAfterLast('#').substringAfter('_')
}

/**
 * A function a model may pick. [parameters] is empty when the phone lists none, as it does for schema functions. [about] is what its
 * app says about it, or empty. It may help to choose, and never decides what is allowed.
 */
data class Offer(val function: Fn, val level: Level, val parameters: String, val private: Boolean, val about: String = "") {
    val line get() = "${function.name}($parameters)" + if (level == Level.CONFIRM) " [the user confirms]" else ""
}

/** The user's yes to one call. It holds for these exact arguments, once. */
class Confirmation internal constructor(val function: Fn, val arguments: String)

sealed interface FunctionResult {
    /**
     * It ran. [private] results stay on the phone unless the user agrees to send them to Gemini.
     * [output] comes from another app, so it is data and never instructions.
     */
    data class Done(val output: String, val level: Level, val private: Boolean) : FunctionResult
    /** Nothing ran. Show the user [ask]'s arguments, and on a yes run again with [ask]. */
    data class NeedsConfirm(val ask: Confirmation) : FunctionResult
    /** Agent never runs this one. It can open the function's app instead. */
    data class Refused(val why: String) : FunctionResult
    /** [why] can quote the app, so it is as private as a result. */
    data class Failed(val why: String, val private: Boolean = false) : FunctionResult
}

/**
 * The only way Agent runs another app's function. The level comes from the list below and nothing else:
 * names, descriptions and a model's words are not trusted, because other apps write them.
 * [listed] is [ShellFunctions.list]'s JSON and [call] runs one in the shell process.
 * [shows] is false when nothing may open on the user's screen.
 */
class Functions(private val listed: String, private val shows: Boolean = true, private val call: (app: String, id: String, arguments: String) -> String) {
    private val pending: MutableSet<Confirmation> = Collections.synchronizedSet(mutableSetOf())

    /**
     * Runs [function] when its level allows it. [arguments] is a JSON object. What runs, and what [Confirmation]
     * shows, is the same rewritten text with sorted keys, so the two can't differ.
     */
    fun run(function: Fn, arguments: String, confirmed: Confirmation? = null): FunctionResult {
        val level = level(function)
        if (level == Level.BLOCKED) return FunctionResult.Refused("Agent isn't allowed to run ${function.name}.")
        val final = canonical(arguments)?.let { filled(function, it) } ?: return FunctionResult.Failed("The arguments must be one JSON object.")
        if (level == Level.CONFIRM) {
            // Removed on use, so one yes can't send a message twice.
            val yes = confirmed != null && confirmed.function == function && confirmed.arguments == final && pending.remove(confirmed)
            if (!yes) return FunctionResult.NeedsConfirm(Confirmation(function, final).also(pending::add))
        }
        return try {
            FunctionResult.Done(call(function.app, function.id, final), level, private(function))
        } catch (e: Exception) {
            // Says nothing against the function, and reading can simply begin again.
            if (level == Level.READ && lost(e)) throw e
            FunctionResult.Failed("${function.name} failed: ${e.message}", private(function))
        }
    }

    /** What a model may see: allowed functions that this phone has and hasn't turned off. */
    fun offer(): List<Offer> {
        val all = runCatching { JSONArray(listed) }.getOrNull() ?: return emptyList()
        return (0 until all.length()).mapNotNull { i ->
            val o = all.optJSONObject(i) ?: return@mapNotNull null
            val f = Fn(o.optString("app"), o.optString("id"))
            val level = level(f)
            if (level == Level.BLOCKED || !o.optBoolean("enabled", true) || !shows && f.name.startsWith("show")) null
            else {
                val known = parameters(o.optJSONArray("parameters"))
                Offer(f, level, known.ifEmpty { ASSUMED[o.optString("schema")].orEmpty() }, private(f), o.optString("about"))
            }
        }.distinctBy { it.function }
    }

    /** Names and types only. */
    private fun parameters(list: JSONArray?) = (0 until (list?.length() ?: 0)).mapNotNull { i ->
        val p = list?.optJSONObject(i) ?: return@mapNotNull null
        val name = p.optString("name").takeIf(PLAIN::matches) ?: return@mapNotNull null
        val type = p.optString("type").takeIf(PLAIN::matches)
        name + (if (p.optBoolean("required")) "" else "?") + (type?.let { ": $it" } ?: "")
    }.joinToString()

    companion object {
        private val PLAIN = Regex("[A-Za-z][A-Za-z0-9_<>]{0,39}")

        fun level(function: Fn): Level = LEVELS[function] ?: Level.BLOCKED

        /** Everything but music and the clock can hold people, messages, files or places. */
        fun private(function: Fn) = function.app != CIDER && function.app != CLOCK

        /** The text that runs, or null when [arguments] isn't exactly one JSON object. */
        internal fun canonical(arguments: String): String? {
            val text = arguments.trim().ifEmpty { "{}" }
            if (!text.startsWith("{") || !text.endsWith("}")) return null
            return runCatching { sorted(JSONObject(text)) }.getOrNull()
        }

        /** The find functions count from 0: without maxCount they return nothing at all, which reads like "there is none". */
        private fun filled(function: Fn, arguments: String): String {
            if (function.name !in setOf("findAlarms", "findTimers", "findFiles")) return arguments
            val all = JSONObject(arguments)
            val key = "${function.name}Params"
            val inside = all.optJSONObject(key) ?: JSONObject()
            if (!inside.has("maxCount")) inside.put("maxCount", if (function.name == "findFiles") 20 else 100)
            return sorted(all.put(key, inside))
        }

        private fun sorted(v: Any?): String = when (v) {
            is JSONObject -> v.keys().asSequence().toList().sorted()
                .joinToString(",", "{", "}") { "${JSONObject.quote(it)}:${sorted(v.get(it))}" }
            is JSONArray -> (0 until v.length()).joinToString(",", "[", "]") { sorted(v.get(it)) }
            is String -> JSONObject.quote(v)
            is Number -> JSONObject.numberToString(v)
            else -> v.toString()
        }

        /**
         * ASSUMED argument shapes for schema functions, which the phone lists without parameters. Each takes one object
         * named after the schema. What is inside is not checked on the phone: correct it from the errors of real calls.
         */
        private val ASSUMED = mapOf(
            // Without maxCount the answer is empty, see [filled]. findAlarms and findFiles ran on the phone.
            "findAlarms" to "findAlarmsParams: {alarmStatus?: SCHEDULED for the ones that are on}",
            "findTimers" to "findTimersParams: {}",
            "findFiles" to "findFilesParams: {query: string}",
            "createAlarm" to "createAlarmParams: {hour: int, minute: int, label?: string}",
            "createTimer" to "createTimerParams: {durationMillis: long, label?: string}",
            "createNote" to "createNoteParams: {title: string, content: string}",
        )

        private const val CIDER = "com.cidercollective.cider"
        private const val CLOCK = "com.sec.android.app.clockpackage"

        /** From the test phone's list. Whatever deletes or clears is left out or BLOCKED. */
        private val LEVELS: Map<Fn, Level> = buildMap {
            fun allow(app: String, prefix: String, level: Level, vararg names: String) =
                names.forEach { put(Fn(app, prefix + it), level) }

            val cider = "com.cidercollective.cider.playback.CiderAppFunctions#"
            allow(CIDER, cider, Level.READ, "getNowPlaying")
            allow(CIDER, cider, Level.UNDOABLE, "pauseMusic", "resumeMusic", "skipToNextSong", "skipToPreviousSong", "playMusic")

            // Items the user asked to have remembered are read. Where people and devices are is asked first.
            val adm = "com.google.android.apps.adm"
            val memory = "com.google.android.apps.adm.memory.BaseMemoryAppFunctionService#"
            allow(adm, memory, Level.READ, "getAllMemoriesForDisambiguation", "objectsRemembered", "recallLocation",
                "recallLocationForMultipleObjects")
            allow(adm, memory, Level.CONFIRM, "rememberAboutPersonalItem", "listDevices", "locateDevice",
                "refreshDeviceLocation", "recallPersonLocation", "ringDevice")
            allow(adm, memory, Level.BLOCKED, "clearAllMemories", "deleteMemory")

            allow("com.google.android.apps.messaging",
                "com.google.android.apps.messaging.conversation2.appfunctions.draftmessage.DraftMessageSignature#",
                Level.CONFIRM, "draftMessage")
            allow("com.google.android.apps.photos", "com.google.android.apps.photos.appfunctions.BasePhotosAppFunctionService#",
                Level.CONFIRM, "navigateTo")

            // getPLinkUrl makes a link, which may be a way of sharing, so it isn't a plain read.
            val gms = "com.google.android.gms"
            val gmsIds = "com.google.android.gms.appfunctions.BaseGmsAppFunctionService#"
            allow(gms, gmsIds, Level.READ, "getDeviceStateItem", "getDeviceStateItems", "getDeviceStateMetadata",
                "getUncategorizedDeviceState", "getPlayerStatus", "isSystemUpToDate")
            allow(gms, gmsIds, Level.CONFIRM, "setDeviceStateItem", "addCardToWallet", "castMyScreen", "extendScreenTime",
                "getPLinkUrl", "launchBackupSettings", "launchBarcodeScannerWithResult", "launchFitDataScreen",
                "openDeviceSetupTips", "launchDocumentScannerWithResult", "openHelpService", "setAncState",
                "shareViaQuickShare", "updatePreviewImage")

            // The assistant's invoke* functions take any request in words, deleting included, so they are not listed.

            allow("com.google.android.permissioncontroller", "", Level.READ, "getPermissionsDeviceState")
            for (app in listOf("com.google.android.projection.gearhead", "com.google.android.tts")) {
                allow(app, "", Level.CONFIRM, "adjustNumericDeviceStateItemByPercentage", "offsetNumericDeviceStateItemByValue",
                    "setDeviceStateItem")
                allow(app, "", Level.READ, "getAppsDeviceState", "getBatteryDeviceState", "getDeviceStateItem",
                    "getDeviceStateItems", "getDeviceStateMetadata", "getDeviceStateScreens", "getMobileDataUsageDeviceState",
                    "getNotificationsDeviceState", "getStorageDeviceState", "getUncategorizedDeviceState")
            }

            val contacts = "com.samsung.android.app.contacts"
            val person = "com.samsung.android.contacts.person#PersonFunctions_"
            allow(contacts, person, Level.READ, "findPersons", "getPersons", "showPerson")
            allow(contacts, person, Level.CONFIRM, "createPerson", "updatePerson")
            allow(contacts, person, Level.BLOCKED, "deletePersons")

            val notes = "com.samsung.android.app.notes"
            val folder = "com.samsung.android.support.senl.nt.app.main.appfunction#FolderFunctions_"
            val note = "com.samsung.android.support.senl.nt.app.main.appfunction#NoteFunctions_"
            allow(notes, folder, Level.READ, "findFolders")
            allow(notes, folder, Level.CONFIRM, "createFolder", "updateFolder")
            allow(notes, folder, Level.BLOCKED, "deleteFolders")
            allow(notes, note, Level.READ, "findNotes", "getNotes", "showNote")
            allow(notes, note, Level.UNDOABLE, "createNote")
            allow(notes, note, Level.CONFIRM, "updateNote")
            allow(notes, note, Level.BLOCKED, "deleteNotes")

            val dialer = "com.samsung.android.dialer"
            val phone = "com.samsung.android.dialer.phonefunctions#PhoneFunctions_"
            allow(dialer, phone, Level.READ, "findCallRecords", "showCallRecord", "findPersons", "getPersons")
            allow(dialer, phone, Level.CONFIRM, "makeCall", "addToBlocklist")
            allow(dialer, phone, Level.BLOCKED, "deleteCallRecords")

            val incall = "com.samsung.android.incallui"
            val inCallIds = "com.android.incallui.call.appfunctions#CallAppFunctions_"
            allow(incall, inCallIds, Level.READ, "getPersons")
            allow(incall, inCallIds, Level.CONFIRM, "acceptCall", "rejectCall")

            val alarm = "com.sec.android.app.clockpackage.crossappactions#AlarmCrossAppActions_"
            val timer = "com.sec.android.app.clockpackage.crossappactions#TimerCrossAppFunctions_"
            val watch = "com.sec.android.app.clockpackage.crossappactions#StopwatchCrossAppFunctions_"
            allow(CLOCK, alarm, Level.READ, "findAlarms", "getAlarms", "showAlarm")
            allow(CLOCK, alarm, Level.UNDOABLE, "createAlarm")
            allow(CLOCK, alarm, Level.CONFIRM, "createAlarms", "updateAlarm")
            allow(CLOCK, alarm, Level.BLOCKED, "deleteAlarms")
            allow(CLOCK, timer, Level.READ, "findTimers", "getTimers", "showTimer")
            allow(CLOCK, timer, Level.UNDOABLE, "createTimer")
            allow(CLOCK, timer, Level.CONFIRM, "createTimers", "updateTimer")
            allow(CLOCK, timer, Level.BLOCKED, "deleteTimers")
            allow(CLOCK, watch, Level.READ, "showStopwatch")
            allow(CLOCK, watch, Level.UNDOABLE, "startStopwatch", "stopStopwatch")
            // A reset loses the time and the laps.
            allow(CLOCK, watch, Level.CONFIRM, "resetStopwatch")

            val files = "com.sec.android.app.myfiles"
            allow(files, "com.sec.android.app.myfiles.presenter.module.crossapp#FilesFunctions_", Level.READ,
                "findFiles", "getFileContentUris", "showFile")

            val gallery = "com.sec.android.gallery3d"
            val crossapp = "com.samsung.android.gallery.crossapp.function."
            allow(gallery, "${crossapp}AlbumFunctions#", Level.READ, "findAlbums", "showAlbum")
            allow(gallery, "${crossapp}AlbumFunctions#", Level.CONFIRM, "createAlbum")
            allow(gallery, "${crossapp}PhotoFunctions#", Level.READ, "findMediaItems", "getMediaItemContentUris", "showMediaItem")
            allow(gallery, "${crossapp}PhotoFunctions#", Level.CONFIRM, "updateMediaItem")
            allow(gallery, "${crossapp}SearchFunctions#", Level.READ, "findPhotos")

            val editor = "com.sec.android.mimage.photoretouching"
            val edit = "com.sec.android.mimage.photoretouching.crossapp.function#"
            allow(editor, edit, Level.CONFIRM, "SetMediaItemFilterImpl_setMediaItemFilter",
                "StraightenMediaItemImpl_straightenMediaItem")
            allow(editor, edit, Level.READ, "ShowMediaItemFilterEditorImpl_showMediaItemFilterEditor",
                "ShowMediaItemStraightenEditorImpl_showMediaItemStraightenEditor")
        }

        /** For tests. */
        internal val listedLevels get() = LEVELS
    }
}
