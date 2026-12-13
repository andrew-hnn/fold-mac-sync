package io.github.andrewhnn.foldsync.shizuku;

import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import io.github.andrewhnn.foldsync.shizuku.IClipCallback;
import io.github.andrewhnn.foldsync.shizuku.IVolumeCallback;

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

    /**
     * Call audio to the Mac (protocol v5): connects to the first reachable of [addrsCsv] (IPv4, comma separated)
     * on [port], sends the call's far-end audio sealed with [sendKey] (kFoldToMac) and, if [mic], plays the
     * Mac's mic frames (sealed with [recvKey], kMacToFold) into the call (experimental). Returns at once:
     * "started ...", "busy same call" or "error <reason>". Logs counts and levels only (tag FoldSyncCallAudio).
     */
    String startCallAudio(String addrsCsv, int port, String callId, in byte[] sendKey, in byte[] recvKey, boolean mic) = 8;

    /** Ends the call-audio stream, if any. Returns "stopping" or "idle". */
    String stopCallAudio() = 9;

    /**
     * Restores the Fold's voice-call volume / mute saved when a call-audio stream silenced the earpiece (also done
     * when the stream ends). No-op if nothing is saved. Returns "restored ...", "nothing saved" or an error.
     */
    String restoreCallVolume() = 10;

    /**
     * Handoff (protocol v6): the top task of the default display. "pkg", "cls", "data" (task intent data,
     * optional), or "error". Cheap (~0.4 ms); polled every 0.5 s while the Mac is subscribed and the screen is on.
     */
    Bundle handoffTopTask() = 11;

    /**
     * Handoff deep read for [pkg], on a click on the Mac: "title"/"artist" (media session), "domains" (String[],
     * verified app links), and with [screen] "url" (browser address bar) / "place" (Maps). Blocks up to ~10 s.
     */
    Bundle handoffRead(String pkg, boolean screen) = 12;

    /**
     * Removes FoldSync's own entries (the hover highlight service of older builds) from the enabled
     * accessibility services, leaving other services as they are. Returns "removed", "absent" or "error ...".
     */
    String removeHoverService() = 13;

    /**
     * AirPlay audio: records the whole audio output (REMOTE_SUBMIX) as 16-bit stereo PCM at [sampleRate] and
     * returns the read end of a pipe carrying it, or null if capture could not start. Playback leaves the Fold's
     * speaker while it runs. Ends when stopOutputAudio is called or the app closes the pipe.
     */
    ParcelFileDescriptor startOutputAudio(int sampleRate) = 14;

    /** Ends the output-audio capture, if any. */
    void stopOutputAudio() = 15;

    /**
     * AirPlay audio from one app: an AudioPolicy loopback mix of [uid]'s playback, as startOutputAudio returns it.
     * That app's audio leaves the Fold's speaker and is captured before volume; other apps play as usual.
     * Null if the policy could not be registered.
     */
    ParcelFileDescriptor startAppAudio(int sampleRate, int uid) = 16;

    /**
     * The uid of the app chosen as "A single app" in the active MediaProjection's consent prompt (matched by the
     * projection's launch cookie to a task), or -1 for the entire screen, no projection, or unknown.
     */
    int projectedAppUid() = 17;

    /**
     * Puts the built-in speaker in absolute-volume mode starting at [percent]: the media volume bar then reports to
     * [callback] (0..100) instead of attenuating the speaker. Restored by stopSpeakerVolume, or when the app or
     * this process dies. Returns "ok ..." or "error <reason>".
     */
    String startSpeakerVolume(int percent, IVolumeCallback callback) = 18;

    /** Restores the speaker's normal volume behaviour and media volume. Returns "restored ..." or "idle". */
    String stopSpeakerVolume() = 19;
}
