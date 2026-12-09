package io.github.andrewhnn.foldsync.screen;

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
}
