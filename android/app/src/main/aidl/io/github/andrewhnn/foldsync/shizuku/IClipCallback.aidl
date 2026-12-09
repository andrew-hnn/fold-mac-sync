package io.github.andrewhnn.foldsync.shizuku;

/** Implemented in the app process; called from the Shizuku UserService (shell uid). */
interface IClipCallback {
    /** Primary clip changed to non-sensitive text of at most 32 KiB UTF-8. */
    oneway void onClip(String text) = 1;
}
