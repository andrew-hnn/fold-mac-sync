package io.github.andrewhnn.foldsync.shizuku;

/** The Fold's media volume bar while the speaker is in absolute-volume mode (see IClipService.startSpeakerVolume). */
oneway interface IVolumeCallback {
    /** [percent] 0..100 as the bar shows it; [muted] when the bar is muted. */
    void onVolume(int percent, boolean muted);
}
