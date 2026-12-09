package io.github.andrewhnn.foldsync.notif

import android.content.Context

/**
 * Notification mirroring settings: master switch (default on), per-app "Mirror to Mac" (default on;
 * only disabled packages are stored) and the apps seen posting notifications, with their labels.
 */
class NotifPrefs private constructor(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** In-memory copy of seen packages so the listener writes prefs only for new apps. */
    @Volatile private var seenCache: Set<String> = prefs.getStringSet(KEY_SEEN, emptySet())?.toSet() ?: emptySet()

    var masterEnabled: Boolean
        get() = prefs.getBoolean(KEY_MASTER, true)
        set(v) = prefs.edit().putBoolean(KEY_MASTER, v).apply()

    fun isAppEnabled(pkg: String): Boolean = pkg !in (prefs.getStringSet(KEY_APPS_OFF, emptySet()) ?: emptySet())

    fun setAppEnabled(pkg: String, enabled: Boolean) {
        val off = (prefs.getStringSet(KEY_APPS_OFF, emptySet()) ?: emptySet()).toMutableSet()
        if (enabled) off.remove(pkg) else off.add(pkg)
        prefs.edit().putStringSet(KEY_APPS_OFF, off).apply()
    }

    /** Records an app seen posting a notification (label refreshed only the first time). */
    @Synchronized
    fun markSeen(pkg: String, label: String) {
        if (pkg in seenCache) return
        seenCache = seenCache + pkg
        prefs.edit()
            .putStringSet(KEY_SEEN, seenCache)
            .putString(KEY_LABEL_PREFIX + pkg, label)
            .apply()
    }

    /** Seen apps as (pkg, label), sorted by label. */
    fun seenApps(): List<Pair<String, String>> =
        (prefs.getStringSet(KEY_SEEN, emptySet()) ?: emptySet())
            .map { it to (prefs.getString(KEY_LABEL_PREFIX + it, null) ?: it) }
            .sortedBy { it.second.lowercase() }

    companion object {
        private const val PREFS = "notif"
        private const val KEY_MASTER = "master"
        private const val KEY_APPS_OFF = "apps_off"
        private const val KEY_SEEN = "seen"
        private const val KEY_LABEL_PREFIX = "label:"

        @Volatile private var instance: NotifPrefs? = null

        fun get(context: Context): NotifPrefs =
            instance ?: synchronized(this) { instance ?: NotifPrefs(context).also { instance = it } }
    }
}
