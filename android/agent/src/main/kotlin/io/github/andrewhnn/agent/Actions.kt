package io.github.andrewhnn.agent

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.ContactsContract.CommonDataKinds.Phone
import java.time.LocalTime

/** Carries out a [Command]. Calls stop at the dialer, so the user makes the call. */
object Actions {
    private fun launchers(ctx: Context) =
        ctx.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)

    fun apps(ctx: Context): List<String> = launchers(ctx).map { it.loadLabel(ctx.packageManager).toString() }

    /** What was done, or null when this needs Gemma or Gemini after all. */
    fun run(ctx: Context, command: Command): String? = try {
        when (command) {
            is Command.OpenApp -> {
                val info = launchers(ctx).firstOrNull { it.loadLabel(ctx.packageManager).toString() == command.label }?.activityInfo
                val intent = info?.let { ctx.packageManager.getLaunchIntentForPackage(it.packageName) }
                intent?.let { ctx.startActivity(it); "Opened ${command.label}" }
            }
            is Command.Timer -> {
                start(ctx, Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, command.seconds).putExtra(AlarmClock.EXTRA_SKIP_UI, true))
                "Timer set for " + listOf(command.seconds / 3600 to "h", command.seconds / 60 % 60 to "min", command.seconds % 60 to "s")
                    .filter { it.first > 0 }.joinToString(" ") { "${it.first} ${it.second}" }
            }
            is Command.Alarm -> {
                val time = LocalTime.of(command.hour, command.minute)
                // Android sets the next occurrence, which isn't tomorrow when the time is still to come today.
                if (command.tomorrow && time.isAfter(LocalTime.now())) null
                else {
                    start(ctx, Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, command.hour)
                        .putExtra(AlarmClock.EXTRA_MINUTES, command.minute).putExtra(AlarmClock.EXTRA_SKIP_UI, true))
                    "Alarm set for $time"
                }
            }
            is Command.Call -> number(ctx, command.name)?.let { (name, number) ->
                start(ctx, Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
                "Ready to call $name"
            }
            is Command.Flashlight -> {
                val cameras = ctx.getSystemService(CameraManager::class.java)
                cameras.cameraIdList.firstOrNull { cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }?.let {
                    cameras.setTorchMode(it, command.on)
                    if (command.on) "Flashlight on" else "Flashlight off"
                }
            }
        }
    } catch (_: ActivityNotFoundException) { null }

    private fun start(ctx: Context, intent: Intent) = ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    /** The one contact with this name, or null when none or several fit. */
    private fun number(ctx: Context, name: String): Pair<String, String>? {
        if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        val uri = Uri.withAppendedPath(Phone.CONTENT_FILTER_URI, Uri.encode(name))
        val found = mutableListOf<Triple<Long, String, String>>()
        ctx.contentResolver.query(uri, arrayOf(Phone.CONTACT_ID, Phone.DISPLAY_NAME, Phone.NUMBER), null, null, "${Phone.IS_SUPER_PRIMARY} DESC")?.use { c ->
            while (c.moveToNext()) found += Triple(c.getLong(0), c.getString(1).orEmpty(), c.getString(2).orEmpty())
        }
        val people = found.filter { it.third.isNotEmpty() }.let { all -> all.filter { it.second.equals(name, ignoreCase = true) }.ifEmpty { all } }
        return people.firstOrNull()?.takeIf { p -> people.all { it.first == p.first } }?.let { it.second to it.third }
    }
}
