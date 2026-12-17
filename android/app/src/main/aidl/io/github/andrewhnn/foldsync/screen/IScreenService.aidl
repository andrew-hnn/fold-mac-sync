package io.github.andrewhnn.foldsync.screen;

import android.os.Bundle;
import io.github.andrewhnn.foldsync.screen.IScreenCallback;

/** Screen sharing helpers running as shell (uid 2000) in a Shizuku UserService process. */
interface IScreenService {
    /** Shizuku calls this transaction code to tear the service down (required by Shizuku). */
    void destroy() = 16777114;

    /**
     * Mirror mode: connects to the Mac (first of [addrs] that answers on [port]), then captures
     * display 0, streams it and injects the Mac's input until the session ends. Blocks until
     * connected. Returns null on success, else the reason it could not start.
     */
    String startMirror(String sid, in String[] addrs, int port, in byte[] sendKey, in byte[] recvKey, IScreenCallback cb) = 1;

    /** Ends the mirror session, if any. */
    void stopMirror() = 2;

    /**
     * Starts an activity of this app as shell ("am start"), which is allowed from the background
     * where the app itself is not. Returns null on success, else the error output.
     */
    String startActivity(String component, String sid, int userId) = 3;

    /**
     * App mode: creates a new virtual display of [w] x [h] at [dpi] on the Fold, opens an app on it
     * ([launch]: "intent" = a notification's content PendingIntent, "pkg" = fallback package whose
     * launcher activity is started), and streams that display to the Mac like mirror mode.
     */
    String startApp(String sid, in String[] addrs, int port, in byte[] sendKey, in byte[] recvKey, IScreenCallback cb,
                    int w, int h, int dpi, in Bundle launch) = 4;

    /**
     * Universal Control: connects to the Mac like startMirror, sends no video, and injects the Mac's
     * mouse and keyboard into display 0 (docs/protocol.md "Universal Control"). Runs alongside a mirror
     * or app session. Returns null on success, else the reason it could not start.
     */
    String startControl(String sid, in String[] addrs, int port, in byte[] sendKey, in byte[] recvKey, IScreenCallback cb) = 5;

    /** Ends the control session, if any. */
    void stopControl() = 6;

    /**
     * Universal Control over Bluetooth, when the Mac can't be reached on the Wi-Fi: like startControl,
     * but frames go through the app, which owns the GATT server (IScreenCallback.onControlSend out,
     * controlFrame in, already decrypted). Returns null on success, else the reason.
     */
    String startControlBle(String sid, IScreenCallback cb) = 7;

    /** A frame from the Mac for the Bluetooth control session [sid]. */
    oneway void controlFrame(String sid, byte type, in byte[] payload) = 8;
}
