#include "X7Voice.h"
#include "whisper.h"
#include <algorithm>
#include <cmath>
#include <cstring>
#include <memory>
#include <string>
#include <vector>
#if defined(__ANDROID__)
#include <jni.h>
#endif

int32_t x7_dictate(const char * path, const int16_t * samples, int32_t count, char * text, int32_t size,
                   const char * preferred) {
    if (!path || !samples || count < 0 || count > 480000 || !text || size < 2) return -1;
    text[0] = 0;
    if (count < 6400) return 0;
    try {
        std::vector<float> pcm(count);
        int active = 0;
        for (int i = 0; i < count; ++i) {
            pcm[i] = samples[i] / 32768.0f;
            if (std::abs(pcm[i]) > 0.008f) ++active;
        }
        if (active < 640) return 0;
        whisper_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
        auto config = whisper_context_default_params();
        config.use_gpu = false;
        std::unique_ptr<whisper_context, decltype(&whisper_free)> ctx(
            whisper_init_from_file_with_params(path, config), whisper_free);
        if (!ctx || !whisper_is_multilingual(ctx.get())) return -1;
        auto params = whisper_full_default_params(WHISPER_SAMPLING_BEAM_SEARCH);
        params.n_threads = 3;
        const int fallback = preferred && *preferred ? whisper_lang_id(preferred) : -1;
        std::vector<float> probs(whisper_lang_max_id() + 1);
        if (whisper_pcm_to_mel(ctx.get(), pcm.data(), count, params.n_threads)) return -1;
        int lang = whisper_lang_auto_detect(ctx.get(), 0, params.n_threads, probs.data());
        if (fallback >= 0 && (lang < 0 || (probs[lang] < 0.6f && probs[fallback] >= probs[lang] * 0.5f))) {
            lang = fallback;
        }
        if (lang < 0) return 0;
        params.language = whisper_lang_str(lang);
        params.translate = false;
        params.no_context = true;
        params.no_timestamps = true;
        params.print_realtime = params.print_progress = params.print_timestamps = false;
        params.print_special = false;
        params.suppress_nst = true;
        params.temperature_inc = 0;
        params.beam_search.beam_size = 3;
        if (whisper_full(ctx.get(), params, pcm.data(), count) != 0) return -1;
        std::fill(pcm.begin(), pcm.end(), 0.f);
        std::string result;
        for (int i = 0; i < whisper_full_n_segments(ctx.get()); ++i) {
            if (whisper_full_get_segment_no_speech_prob(ctx.get(), i) >= 0.75f) continue;
            const auto part = whisper_full_get_segment_text(ctx.get(), i);
            if (part) result += part;
        }
        if (result.size() >= static_cast<size_t>(size)) return -1;
        std::memcpy(text, result.c_str(), result.size() + 1);
        return static_cast<int32_t>(result.size());
    } catch (...) { return -1; }
}

#if defined(__ANDROID__)
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_x7_privateai_Dictation_transcribe(JNIEnv * env, jobject, jstring path, jshortArray input, jint count,
                                          jstring preferred) {
    if (!input || !path || count < 0 || count > 480000 || count > env->GetArrayLength(input)) return nullptr;
    std::vector<int16_t> pcm(count);
    if (count) env->GetShortArrayRegion(input, 0, count, pcm.data());
    char text[8192]{};
    const char * file = env->GetStringUTFChars(path, nullptr);
    if (!file) return nullptr;
    const char * lang = preferred ? env->GetStringUTFChars(preferred, nullptr) : nullptr;
    int n = count ? x7_dictate(file, pcm.data(), count, text, sizeof(text), lang) : 0;
    if (lang) env->ReleaseStringUTFChars(preferred, lang);
    env->ReleaseStringUTFChars(path, file);
    std::fill(pcm.begin(), pcm.end(), 0);
    if (n < 0) return nullptr;
    jbyteArray value = env->NewByteArray(n);
    if (value && n) env->SetByteArrayRegion(value, 0, n, reinterpret_cast<jbyte *>(text));
    return value;
}
#endif
