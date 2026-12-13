package io.github.andrewhnn.foldsync.shizuku;

/** Implemented in the app process; called from the clip UserService (shell uid) while the S Pen hovers. */
interface IPenCallback {
    /** The S Pen hovers at ([x], [y]) on display 0 (pixels), or stopped hovering ([visible] false). */
    oneway void onPen(float x, float y, boolean visible) = 1;
}
