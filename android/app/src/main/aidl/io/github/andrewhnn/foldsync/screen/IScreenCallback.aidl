package io.github.andrewhnn.foldsync.screen;

/** Implemented in the app process; called from the screen UserService (shell uid). */
interface IScreenCallback {
    /** The mirror session with this id ended (any side, any reason). */
    oneway void onEnded(String sid, String reason) = 1;
}
