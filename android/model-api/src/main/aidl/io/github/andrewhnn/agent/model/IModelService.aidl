package io.github.andrewhnn.agent.model;

import android.os.ParcelFileDescriptor;
import io.github.andrewhnn.agent.model.IModelCallback;

/** Bound service in the Agent app, protected by the signature permission io.github.andrewhnn.agent.permission.USE_MODELS. */
interface IModelService {
    /** Transcribes a 16 kHz mono 16-bit PCM or WAV file. lang: "auto", "vi" or "en". Returns a request id. */
    int transcribe(in ParcelFileDescriptor audio, String lang, IModelCallback cb);
    /** Text generation with the on-device LLM. Returns a request id. */
    int generate(String system, String prompt, IModelCallback cb);
    void cancel(int id);
    /** One line per engine, for settings screens. */
    String status();
}
