package io.github.andrewhnn.foldsync.shizuku;

/** Implemented in the app process; called from the Shizuku UserService (shell uid). */
interface IContinuityCallback {
    /** The user tapped the Mac's icon in the taskbar. Answer with IClipService.continuityAnswer. */
    oneway void onRequested(int task) = 1;
}
