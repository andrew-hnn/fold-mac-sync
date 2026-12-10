package io.github.andrewhnn.foldsync.shizuku;

import android.os.Bundle;
import io.github.andrewhnn.foldsync.shizuku.IClipCallback;

/**
 * Clipboard listener and instant hotspot, running as shell (uid 2000) in a Shizuku UserService process.
 * The hotspot methods work whether or not the clipboard listener is started.
 */
interface IClipService {
    /** Shizuku calls this transaction code to tear the service down (required by Shizuku). */
    void destroy() = 16777114;

    /**
     * Registers the primary-clip listener for [userId] and reports changes to [callback].
     * Returns "ok <signatures used>" or "error <reason>".
     */
    String start(IClipCallback callback, int userId) = 1;

    /** Unregisters the listener. */
    void stop() = 2;

    /**
     * Instant hotspot: adds the Apple vendor element to the soft AP config if missing, then starts
     * Wi-Fi tethering. Blocks up to ~10 s. Returns "ok <detail>" or "error <reason>" (never the passphrase).
     */
    String hotspotStart() = 3;

    /** Stops Wi-Fi tethering. Returns "ok <detail>" or "error <reason>". */
    String hotspotStop() = 4;

    /**
     * Current hotspot facts: "apState" (int, WifiManager.WIFI_AP_STATE_*, -1 unknown), "ssid", "pass"
     * (String, may be absent), "ie" (boolean, Apple element in the config), "rx" (long, packets received
     * on the AP interface, -1 unknown), "neigh" (int, reachable neighbours on it, -1 unknown).
     */
    Bundle hotspotInfo() = 5;

    /**
     * Reads the live soft AP config: "present"/"missing" for the Apple vendor element. With [reapply] and the
     * element missing, writes it back and returns "reapplied set=<result> now=<present|missing>".
     * "apState" in hotspotInfo is derived from several sources (state API, AP interface up).
     */
    String hotspotCheckIe(boolean reapply) = 6;

    /**
     * Feasibility probe for cell-call audio (logs only, tag FoldSyncCallAudio; no audio content). Runs in the
     * background; returns "started", "busy" or "error <reason>" at once. Call when a call becomes active.
     */
    String probeCallAudio() = 7;
}
