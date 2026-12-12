package io.github.andrewhnn.foldsync.shizuku;

import android.os.ParcelFileDescriptor;

/** Implemented in the app process; called from the Shizuku UserService (shell uid). */
interface IClipCallback {
    /** Primary clip changed to non-sensitive text of at most 32 KiB UTF-8. */
    oneway void onClip(String text) = 1;
    oneway void onClipboardChanged() = 2;
    oneway void onImage(in ParcelFileDescriptor fd) = 3;
    oneway void onFile(in ParcelFileDescriptor fd, String name, String mime) = 4;
}
