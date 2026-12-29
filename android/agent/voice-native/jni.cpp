// JNI for io.github.andrewhnn.agent.voice.Native: DongLao-TTS (ggml) and sea-g2p in one library.
// Built by build.sh. Calls never overlap, so a handle needs no lock. Nothing here logs text.
#include <jni.h>

#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

#include "dtts.h"
#include "frontend.h"
#include "sea_g2p.h"

// Added to sea-g2p by DongLao's capi_phonemize_raw.patch: phonemes without normalising first.
extern "C" char* sea_g2p_phonemize_raw(const sea_g2p* g, const char* text);

namespace {

constexpr int kVoiceDim = 64;

struct Voice {
    std::unique_ptr<dtts::Engine> engine;
    sea_g2p* reader = nullptr;
    std::vector<float> prompt;  // [frames, kVoiceDim]
    ~Voice() { sea_g2p_close(reader); }
};

// Real UTF-8. GetStringUTFChars gives "modified UTF-8", which writes emoji and NUL in ways Rust refuses.
std::string utf8(JNIEnv* env, jstring s) {
    if (!s) throw std::invalid_argument("null string");
    const jsize n = env->GetStringLength(s);
    std::vector<jchar> u((size_t)n);
    env->GetStringRegion(s, 0, n, u.data());
    std::string out;
    out.reserve(u.size() * 2);
    for (size_t i = 0; i < u.size(); i++) {
        uint32_t c = u[i];
        if (c >= 0xD800 && c < 0xDC00 && i + 1 < u.size() && u[i + 1] >= 0xDC00 && u[i + 1] < 0xE000)
            c = 0x10000 + ((c - 0xD800) << 10) + (u[++i] - 0xDC00);
        else if (c >= 0xD800 && c < 0xE000) c = 0xFFFD;
        else if (c == 0) c = ' ';
        if (c < 0x80) out += (char)c;
        else if (c < 0x800) { out += (char)(0xC0 | c >> 6); out += (char)(0x80 | (c & 63)); }
        else if (c < 0x10000) { out += (char)(0xE0 | c >> 12); out += (char)(0x80 | (c >> 6 & 63)); out += (char)(0x80 | (c & 63)); }
        else { out += (char)(0xF0 | c >> 18); out += (char)(0x80 | (c >> 12 & 63)); out += (char)(0x80 | (c >> 6 & 63)); out += (char)(0x80 | (c & 63)); }
    }
    return out;
}

std::string take(char* s) {
    if (!s) throw std::runtime_error("sea-g2p failed");
    std::string out(s);
    sea_g2p_string_free(s);
    return out;
}

void append_words(std::string& to, const std::string& s) {
    for (size_t i = 0; i < s.size();) {
        const size_t b = s.find_first_not_of(" \t\r\n\v\f", i);
        if (b == std::string::npos) return;
        const size_t e = std::min(s.find_first_of(" \t\r\n\v\f", b), s.size());
        if (!to.empty()) to += ' ';
        to.append(s, b, e - b);
        i = e;
    }
}

// The rule the model was trained with (donglaotts/onnx/frontend.py): a sentence with a Vietnamese letter is normalised and
// read whole, so numbers become words; any other sentence is read word by word as English, and its digits are skipped.
std::string phonemes(const sea_g2p* g, const std::string& text) {
    const std::string t = dtts::Frontend::prepare(text);
    std::string out;
    if (dtts::Frontend::has_vietnamese(t)) {
        const std::string words = take(sea_g2p_normalize(g, t.c_str(), 0));
        append_words(out, take(sea_g2p_phonemize_raw(g, words.c_str())));
        return out;
    }
    std::string words;
    append_words(words, t);
    for (size_t i = 0; i < words.size();) {
        const size_t e = std::min(words.find(' ', i), words.size());
        append_words(out, take(sea_g2p_phonemize_raw(g, words.substr(i, e - i).c_str())));
        i = e + 1;
    }
    return out;
}

std::vector<float> read_prompt(const std::string& path) {
    std::unique_ptr<FILE, int (*)(FILE*)> f(fopen(path.c_str(), "rb"), fclose);
    if (!f) throw std::runtime_error("no voice file");
    std::vector<float> v(kVoiceDim * 256);
    v.resize(fread(v.data(), sizeof(float), v.size(), f.get()));
    if (v.empty() || v.size() % kVoiceDim || !feof(f.get())) throw std::runtime_error("not a voice file");
    return v;
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_io_github_andrewhnn_agent_voice_Native_open(JNIEnv* env, jobject, jstring model, jstring dictionary, jstring voice, jint threads) {
    try {
        auto v = std::make_unique<Voice>();
        v->prompt = read_prompt(utf8(env, voice));
        v->reader = sea_g2p_open(utf8(env, dictionary).c_str());
        if (!v->reader) return 0;
        dtts::EngineOptions o;
        o.lm_threads = o.dec_threads = threads < 1 ? 1 : threads > 8 ? 8 : threads;
        v->engine = std::make_unique<dtts::Engine>(utf8(env, model), o);
        const dtts::HParams& h = v->engine->hp();
        if (h.speaker_dim || h.latent_dim != kVoiceDim || (int)(v->prompt.size() / kVoiceDim) > h.max_voice_prompt_frames) return 0;
        return reinterpret_cast<jlong>(v.release());
    } catch (...) {
        return 0;
    }
}

JNIEXPORT jfloatArray JNICALL Java_io_github_andrewhnn_agent_voice_Native_say(JNIEnv* env, jobject, jlong handle, jstring text) {
    if (!handle) return nullptr;
    try {
        Voice& v = *reinterpret_cast<Voice*>(handle);
        const std::vector<int32_t> ids = v.engine->ids_from_phonemes(phonemes(v.reader, utf8(env, text)));
        if (ids.empty()) return nullptr;
        const std::vector<float> wav = v.engine->synthesize(ids.data(), (int)ids.size(), v.prompt.data(), (int)(v.prompt.size() / kVoiceDim), {});
        if (wav.empty()) return nullptr;
        jfloatArray out = env->NewFloatArray((jsize)wav.size());
        if (!out) {
            env->ExceptionClear();
            return nullptr;
        }
        env->SetFloatArrayRegion(out, 0, (jsize)wav.size(), wav.data());
        return out;
    } catch (...) {
        return nullptr;
    }
}

JNIEXPORT jint JNICALL Java_io_github_andrewhnn_agent_voice_Native_rate(JNIEnv*, jobject, jlong handle) {
    return handle ? reinterpret_cast<Voice*>(handle)->engine->hp().sample_rate : 0;
}

JNIEXPORT void JNICALL Java_io_github_andrewhnn_agent_voice_Native_close(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<Voice*>(handle);
}

}  // extern "C"
