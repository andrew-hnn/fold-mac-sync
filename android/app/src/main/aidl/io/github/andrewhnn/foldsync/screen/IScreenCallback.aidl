package io.github.andrewhnn.foldsync.screen;

/** Implemented in the app process; called from the screen UserService (shell uid). */
interface IScreenCallback {
    /** The mirror session with this id ended (any side, any reason). */
    oneway void onEnded(String sid, String reason) = 1;

    /**
     * Universal Control: where to draw the pointer on display 0 (pixels), or hide it. Android shows
     * no pointer for injected mouse events, so the app draws one in an overlay.
     */
    oneway void onPointer(String sid, float x, float y, boolean visible) = 2;

    /** Universal Control over Bluetooth: a frame for the Mac; the app encrypts and sends it. */
    oneway void onControlSend(String sid, byte type, in byte[] payload) = 3;
}
