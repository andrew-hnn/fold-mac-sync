package io.github.andrewhnn.foldsync.pods;

/** Writes the AirPods' battery into the phone's Bluetooth record, as shell, in a Shizuku UserService process. */
interface IPodsShell {
    /** Shizuku calls this transaction code to tear the service down (required by Shizuku). */
    void destroy() = 16777114;

    /**
     * Sets the battery the phone's own screens show for the device at [address]: [level] 0..100, or -1 to
     * remove it. Returns "ok" or "error <reason>".
     */
    String setBattery(String address, int level, boolean charging) = 1;
}
