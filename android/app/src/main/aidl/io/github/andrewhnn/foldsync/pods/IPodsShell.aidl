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

    /**
     * Writes which app lays out the page of the device at [address] in Android's Bluetooth settings. With
     * [onlyOver], only if that is there now. Returns
     * "ok <what was there before>" or "error <reason>".
     */
    String setPage(String address, String value, String onlyOver) = 2;

    /**
     * Sends the phone's media to the device at [address], or from there to the phone itself. Calls stay where they
     * are. Returns "ok", "elsewhere" when there was nothing to move, or "error <reason>".
     */
    String setSound(String address, boolean toDevice) = 3;

    /** Like [setPage], for the device type in the record of [address]. */
    String setType(String address, String value, String onlyOver) = 4;
}
