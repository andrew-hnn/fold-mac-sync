package io.github.andrewhnn.foldsync.shizuku;

import io.github.andrewhnn.foldsync.shizuku.IClipCallback;

/** Clipboard listener running as shell (uid 2000) in a Shizuku UserService process. */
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
}
