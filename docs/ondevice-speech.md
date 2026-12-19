# On-device speech for Recap

The watch applies its existing speech and music checks. On the phone, choose **Settings → Speech engine**, select a variant and tap **Download**. Recap uses Whisper once the files are ready. The separate speech language preference accepts Auto, Vietnamese or English.

## Files and lifecycle

The source is `https://huggingface.co/onnx-community/whisper-large-v3-turbo/resolve/main/<path>`. Paths under `<externalFilesDir>/Recap/models/whisper-large-v3-turbo-<variant>/` mirror the repository.

| Variant | Encoder | Merged decoder |
| --- | --- | --- |
| int8 (default) | `onnx/encoder_model_int8.onnx` (~615 MB) | `onnx/decoder_model_merged_int8.onnx` (~420 MB) |
| q4 (Compact) | `onnx/encoder_model_q4.onnx` (~405 MB) | `onnx/decoder_model_merged_q4.onnx` (~319 MB) |

Each variant includes `tokenizer.json`, `generation_config.json` and `preprocessor_config.json` at its root. Preprocessing constants target this exact export. A data-sync foreground service runs `ModelStore.download`. Progress weights files by approximate size. Cancel keeps partial data. Download resumes with HTTP Range, restarting a file if the server returns 200. Completed files are renamed from `.part` after checking Content-Length. Delete removes the selected directory, including partial downloads and any manually installed QNN files.

## Library API

In `io.github.andrewhnn.models.speech`, share a `ModelStore(context, variant)` per variant. It exposes status, download, cancel, delete and sizeBytes. Read disk-backed properties on a worker thread. Use `WhisperEngine(store, listener)` as a `SpeechEngine` and close it after the last call. Recap releases it before loading Gemma.

- Suspend `load()` opens sessions explicitly. Transcription also loads lazily. A mutex serializes inference.
- Suspend `transcribe(wav, lang)` returns text. Suspend `transcribeSegments(wav, lang)` returns a list with millisecond offsets relative to the supplied WAV. Use a 44-byte PCM header, mono signed 16-bit little-endian samples at 16 kHz and `auto`, `vi` or `en`.
- `status` reports NotDownloaded, Downloading (percent), Ready (CPU or QNN_HTP) or Failed (message). Ready initially assumes CPU when files are present. Opening sessions establishes the actual backend.
- `TimingListener.onWindow` receives encoder and decode milliseconds, generated token count, language and detection probability (null for fixed language). Encoder timing excludes log-mel processing. Retries emit separate timings.
- `Segment.toJson()` and `Segment.fromJson(JSONObject)` use exactly four fields. For example, a service can return the following array.

```json
[{"text":"Xin chào","lang":"vi","startMs":0,"endMs":30000}]
```

## Recognition

Each 30-second window is zero-padded to 480,000 samples. A centered, reflect-padded periodic Hann window, 400-point mixed-radix FFT and 160-sample hop produce 3,000 power frames. Apply 128 area-normalized Slaney filters through 8 kHz, log10 with a 1e-10 floor, clamp to the window maximum minus 8, then scale by (x + 4) / 4.

Auto runs a start-only decoder pass per window and normalizes over language IDs. If Vietnamese and English rank first and second in either order and the runner-up exceeds 25%, the label is `vi+en`. The winning token still drives decoding. This label indicates ambiguity, not word-level language identification.

Greedy decoding starts with [50258, language, 50360, 50364] for transcription without timestamps. The first pass uses empty caches. Subsequent steps reuse encoder keys and values and advance the four decoder layers one token at a time. Apply configured suppression throughout and beginning suppression only on the first prediction. Stop at EOS 50257. At 200 tokens, split once into equal halves (15 seconds each for a full window) and join their transcripts in order. Six consecutive copies of a trigram discard that segment. Its text is empty and its language field carries the sentinel `suspect`. Byte-level BPE pieces are joined before UTF-8 decoding.

Recap rejects blank text, a strict majority of suspect segments, UTF-8 length divided by zlib length above 2.4, or text entirely matching known silence phrases. Rejection ends processing. Unavailable or failed Whisper allows Gemma audio and the existing speech fallbacks. Accepted text goes to Gemma, Nano or configured Claude with the existing conversation rejection and same-day merge logic.

## Hardware and verification

The Snapdragon 8 Gen 3 (SM8650) has no published Qualcomm Whisper assets for this target. The ORT QNN AAR supplies libonnxruntime.so without the QAIRT runtime libraries. CPU sessions use full graph optimization and up to four threads, estimating big cores from maximum frequencies when readable.

For HTP v75, the `qnn` variant loads Qualcomm AI Hub's precompiled `qnn_context_binary` export wrapped as ONNX (`precompiled_qnn_onnx`, QAIRT 2.51, fp16 I/O). Install it manually with adb into `<externalFilesDir>/Recap/models/whisper-large-v3-turbo-qnn/`: `qnn/encoder_onnx/{encoder.onnx,encoder.bin}`, `qnn/decoder_onnx/{decoder.onnx,decoder.bin}`, plus `tokenizer.json`, `generation_config.json` and `preprocessor_config.json`. Nothing is downloaded or bundled. The Gradle build takes `com.qualcomm.qti:qnn-runtime:2.51.0` (overriding ORT's 2.42 pin) and packages only libQnnHtp, libQnnHtpV75Stub, libQnnHtpV75Skel and libQnnSystem for arm64-v8a; the skel must be extracted (`useLegacyPackaging`) so `ADSP_LIBRARY_PATH` can point at `nativeLibraryDir`. The encoder returns the cross-attention caches. The decoder is a fixed 200-slot, one-token graph with in-graph rolling self caches, so the prompt is fed token by token and a window that hits 199 steps is split like the CPU path. When these files exist `Speech.transcript` tries QNN first and falls back to the selected CPU variant. On SM8650 AI Hub measured about 405 ms per encoder window and 7.6 ms per decoder token.

On device, test both variants, interrupted downloads and restart, native empty-cache and pinned-logit execution, memory pressure during model changes, sustained latency and thermals. Compare Vietnamese, English, mixed speech, silence and instrumental recordings. Verify the backend log and use provider profiling to confirm HTP placement when assets exist.

## Planned remote interface

A future SpeechBackend can bind to another app. AIDL sketch follows.

```aidl
interface IModelService {
    int transcribe(in ParcelFileDescriptor pcmOrWavFile, String lang, IModelCallback cb);
    int generate(String system, String prompt, IModelCallback cb);
    void cancel(int id);
    String status();
}

interface IModelCallback {
    void onSegments(int id, String json);
    void onText(int id, String text);
    void onError(int id, String msg);
}
```
