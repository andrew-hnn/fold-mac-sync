package io.github.andrewhnn.agent.model;

import android.os.ParcelFileDescriptor;
import io.github.andrewhnn.agent.model.IModelCallback;

/** Bound service in the Agent app, protected by the signature permission io.github.andrewhnn.agent.permission.USE_MODELS. */
interface IModelService {
    /** Answers a text prompt. Returns a request id. */
    int generate(String system, String prompt, IModelCallback cb);
    /**
     * Answers a prompt about audio. Each clip is a 16 kHz mono 16-bit WAV of at most 30 s, in order.
     * All clips share one context (about 26 tokens per second), so send long recordings in parts.
     */
    int generateFromAudio(in ParcelFileDescriptor[] clips, String prompt, IModelCallback cb);
    void cancel(int id);
    /** One line for settings screens. */
    String status();
}
