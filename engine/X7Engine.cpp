#include "X7Engine.h"
#if defined(__APPLE__)
#include <llama/llama.h>
#include <llama/mtmd-helper.h>
#include "QwenHandoff.hpp"
#include "QwenFixtures.hpp"
#include <sstream>
#else
#include "llama.h"
#include "mtmd-helper.h"
#endif
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <memory>
#include <string>
#include <vector>

namespace {
constexpr int capacity = 4096;
constexpr int chunk = 128;
llama_model * model = nullptr;
llama_context * ctx = nullptr;
std::atomic<bool> interrupted{false};
std::vector<llama_token> cached;

void clear_state() {
    if (ctx) llama_memory_clear(llama_get_memory(ctx), true);
    std::fill(cached.begin(), cached.end(), 0);
    cached.clear();
}

std::atomic<int> layers{0};
bool using_gpu = false;
ggml_backend_dev_t devices[2] = {};

void initialize() {
    static const bool ready = [] {
        llama_log_set([](ggml_log_level, const char * line, void *) {
            if (const char * match = std::strstr(line, "offloaded ")) {
                int n, total;
                if (std::sscanf(match, "offloaded %d/%d layers to GPU", &n, &total) == 2 && n == total)
                    layers.store(n);
            }
        }, nullptr);
        llama_backend_init();
        mtmd_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
        return true;
    }();
    (void) ready;
}

ggml_backend_dev_t graphics() {
    initialize();
    for (size_t i = 0; i < ggml_backend_dev_count(); i++) {
        auto dev = ggml_backend_dev_get(i);
        auto type = ggml_backend_dev_type(dev);
        if (type == GGML_BACKEND_DEVICE_TYPE_GPU || type == GGML_BACKEND_DEVICE_TYPE_IGPU) return dev;
    }
    return nullptr;
}

std::vector<llama_token> tokenize(const char * input, int size) {
    if (!model || !input || size <= 0 || size > 200000) return {};
    const auto * vocab = llama_model_get_vocab(model);
    std::vector<llama_token> result(size + 8);
    int n = llama_tokenize(vocab, input, size, result.data(), result.size(), true, true);
    if (n <= 0) return {};
    result.resize(n);
    return result;
}

bool process(llama_batch_ext * batch, const llama_token * ids, int count) {
    llama_batch_ext_clear(batch);
    for (int i = 0; i < count; ++i) {
        int idx = llama_batch_ext_add_token(batch, 0, ids[i]);
        const llama_pos pos = static_cast<llama_pos>(cached.size()) + i;
        if (idx < 0 || !llama_batch_ext_set_pos(batch, idx, &pos)) return false;
    }
    if (!llama_batch_ext_set_output_logits(batch, count - 1, true)) return false;
    if (llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) {
        clear_state();
        return false;
    }
    cached.insert(cached.end(), ids, ids + count);
    return true;
}
}

const char * x7_gpu() {
    auto dev = graphics();
    return dev ? ggml_backend_dev_description(dev) : "";
}

bool x7_open(const char * path, bool gpu) {
    if (ctx && using_gpu == gpu) return true;
    if (ctx) x7_close();
    initialize();
    devices[0] = gpu ? graphics() : nullptr;
    if (gpu && !devices[0]) return false;
    layers.store(0);
    using_gpu = gpu;
    auto mp = llama_model_default_params();
    mp.devices = devices;
    mp.n_gpu_layers = gpu ? 99 : 0;
    mp.load_mode = LLAMA_LOAD_MODE_MMAP;
    model = llama_model_load_from_file(path, mp);
    if (!model) return false;
    if (gpu && layers.load() <= 0) {
        x7_close();
        return false;
    }
    auto cp = llama_context_default_params();
    cp.offload_kqv = gpu;
    cp.op_offload = gpu;
    cp.n_ctx = capacity;
    cp.n_batch = cp.n_ubatch = chunk;
    cp.n_threads = 4;
    cp.n_threads_batch = 8;
    cp.n_outputs_max = 1;
    cp.abort_callback = [](void *) { return interrupted.load(); };
    ctx = llama_init_from_model(model, cp);
    if (!ctx) {
        llama_model_free(model);
        model = nullptr;
    }
    return ctx != nullptr;
}

void x7_interrupt(bool cancel) { interrupted.store(cancel); }

void x7_clear() { clear_state(); }

void x7_close() {
    clear_state();
    if (ctx) llama_free(ctx);
    if (model) llama_model_free(model);
    ctx = nullptr;
    model = nullptr;
}

int32_t x7_count(const char * text, int32_t size) {
    return static_cast<int32_t>(tokenize(text, size).size());
}

static int32_t generate(const char * prompt, int32_t size, int32_t limit, int32_t threads,
                        int32_t batch_threads, X7Stream stream, void * user, bool imageReady) {
    if (!ctx || limit < 1 || limit > 1024) return -1;
    if (threads < 1 || threads > 4 || batch_threads < 1 || batch_threads > 8) return -1;
    llama_set_n_threads(ctx, threads, batch_threads);
    std::unique_ptr<llama_batch_ext, decltype(&llama_batch_ext_free)> batch(
        llama_batch_ext_init(ctx), llama_batch_ext_free);
    if (!batch) return -1;
    if (!imageReady) {
        auto tokens = tokenize(prompt, size);
        if (tokens.empty() || tokens.size() + limit > capacity) return -2;
        if (cached.size() >= tokens.size() || !std::equal(cached.begin(), cached.end(), tokens.begin())) {
            clear_state();
        }
        while (cached.size() < tokens.size()) {
            if (interrupted.load()) return -3;
            const int n = std::min<int>(chunk, tokens.size() - cached.size());
            if (!process(batch.get(), tokens.data() + cached.size(), n)) return interrupted.load() ? -3 : -1;
        }
    }

    const auto * vocab = llama_model_get_vocab(model);
    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(
        llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_k(20));
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_penalties(llama_vocab_n_tokens(vocab), 96, 1.05f, 0.f, 0.f));
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_p(0.9f, 1));
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_temp(0.55f));
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    for (int i = 0; i < limit; ++i) {
        if (interrupted.load()) return -3;
        auto id = llama_sampler_sample(sampler.get(), ctx, -1);
        if (llama_vocab_is_eog(vocab, id)) return i;
        char piece[1024];
        int n = llama_token_to_piece(vocab, id, piece, sizeof(piece), 0, false);
        if (n < 0) return -1;
        if (!stream || !stream(piece, n, user)) return -1;
        if (interrupted.load()) return -3;
        if (i + 1 < limit && !process(batch.get(), &id, 1)) return interrupted.load() ? -3 : -1;
    }
    return limit;
}

int32_t x7_generate(const char * prompt, int32_t size, int32_t limit, int32_t threads,
                    int32_t batch_threads, X7Stream stream, void * user) {
    return generate(prompt, size, limit, threads, batch_threads, stream, user, false);
}

int32_t x7_generate_image(const char * prompt, int32_t size, const char * projector,
                          const uint8_t * rgb, int32_t width, int32_t height, int32_t limit,
                          int32_t threads, int32_t batch_threads, X7Stream stream, void * user) {
    if (!ctx || !prompt || size <= 0 || size > 200000 || !projector || !rgb ||
        width < 1 || height < 1 || width > 1024 || height > 1024 ||
        threads < 1 || threads > 4 || batch_threads < 1 || batch_threads > 8 ||
        limit < 1 || limit > 1024) return -1;
    if (interrupted.load()) return -3;
    clear_state();
    struct Reset { ~Reset() { clear_state(); } } reset;
    try {
        std::string text(prompt, size);
        const std::string header = "<|im_start|>user\n";
        const size_t start = text.rfind(header);
        if (start == std::string::npos) return -1;
        const size_t split = start + header.size();
        auto config = mtmd_context_params_default();
        config.use_gpu = using_gpu;
        config.device = using_gpu ? devices[0] : nullptr;
        config.warmup = false;
        config.n_threads = batch_threads;
        config.image_min_tokens = 32;
        config.image_max_tokens = 256;
        config.progress_callback = [](float, void *) { return !interrupted.load(); };
        std::unique_ptr<mtmd_context, decltype(&mtmd_free)> vision(
            mtmd_init_from_file(projector, model, config), mtmd_free);
        if (!vision || !mtmd_support_vision(vision.get())) return interrupted.load() ? -3 : -4;
        std::unique_ptr<mtmd_bitmap, decltype(&mtmd_bitmap_free)> bitmap(
            mtmd_bitmap_init(width, height, rgb), mtmd_bitmap_free);
        std::unique_ptr<mtmd_input_chunks, decltype(&mtmd_input_chunks_free)> chunks(
            mtmd_input_chunks_init(), mtmd_input_chunks_free);
        if (!bitmap || !chunks) return -4;
        mtmd_input_text prefix{text.data(),split,false,true}, suffix{text.data()+split,text.size()-split,false,true};
        mtmd_input_part a{&prefix,nullptr}, b{nullptr,bitmap.get()}, c{&suffix,nullptr};
        const mtmd_input_part * parts[]{&a,&b,&c};
        if (mtmd_tokenize_from_parts(vision.get(), chunks.get(), parts, 3, true)) return -4;
        if (mtmd_helper_get_n_tokens(chunks.get()) + limit > capacity) return -2;
        llama_set_n_threads(ctx, threads, batch_threads);
        llama_pos past = 0;
        if (interrupted.load() || mtmd_helper_eval_chunks(vision.get(), ctx, chunks.get(), 0, 0,
                                                        chunk, true, &past)) return interrupted.load() ? -3 : -4;
        if (past < 1 || past > capacity - limit) return -2;
        // M-RoPE positions can differ from the image token count. Never reuse this prefix for text.
        cached.resize(past, LLAMA_TOKEN_NULL);
    } catch (...) { return -4; }
    return generate(prompt, size, limit, threads, batch_threads, stream, user, true);
}

X7Result x7_measure(int32_t threads, int32_t batch_threads) {
    if (!ctx || threads < 1 || threads > 4 || batch_threads < 1 || batch_threads > 8) return {};
    llama_set_n_threads(ctx, threads, batch_threads);
    const char prompt[] = "<|im_start|>user\nContinúa la serie hasta el número veinte. "
        "Separa los números con coma y espacio.<|im_end|>\n<|im_start|>assistant\n"
        "<think>\n\n</think>\n\n1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20";
    auto ids = tokenize(prompt, sizeof(prompt) - 1);
    constexpr int steps = 16;
    const int prefix = static_cast<int>(ids.size()) - steps - 1;
    if (prefix < 8 || prefix > chunk) return {};
    std::unique_ptr<llama_batch_ext, decltype(&llama_batch_ext_free)> batch(
        llama_batch_ext_init(ctx), llama_batch_ext_free);
    if (!batch) return {};
    const int n = llama_vocab_n_tokens(llama_model_get_vocab(model));
    X7Result result{};
    result.gpu_layers = layers.load();
    int64_t prefill = 0, decoding = 0;
    // Feed the same reference tokens even if two devices disagree on an argmax.
    for (int pass = 0; pass <= 2; ++pass) {
        clear_state();
        auto start = ggml_time_us();
        if (interrupted.load() || !process(batch.get(), ids.data(), prefix)) return {};
        int64_t first = 0;
        for (int i = 0; i <= (pass == 0 ? 1 : steps); ++i) {
            if (interrupted.load()) return {};
            if (i && !process(batch.get(), &ids[prefix + i - 1], 1)) return {};
            const float * logits = llama_get_logits_ith(ctx, -1);
            if (!logits || !std::isfinite(logits[ids[prefix + i]])) return {};
            auto best = std::max_element(logits, logits + n);
            if (!std::isfinite(*best)) return {};
            if (pass > 0 && best - logits == ids[prefix + i]) ++result.correct;
            if (i == 0) first = ggml_time_us();
        }
        if (pass > 0) {
            prefill += first - start;
            decoding += ggml_time_us() - first;
        }
    }
    clear_state();
    if (prefill <= 0 || decoding <= 0 || interrupted.load()) return {};
    result.first_ms = prefill / 2000.0;
    result.tokens_per_second = steps * 2e6 / decoding;
    return result;
}

double x7_score(X7Result result) {
    if (result.correct < 28 || result.first_ms <= 0 || result.tokens_per_second <= 0 ||
        !std::isfinite(result.first_ms) || !std::isfinite(result.tokens_per_second)) return 0;
    return result.first_ms + 63000.0 / result.tokens_per_second;
}

#if defined(__APPLE__)
X7HandoffResult x7_test_handoff(const uint8_t * data, int32_t size) {
    if(!ctx || !using_gpu || layers.load()!=33 || !data || size<16 || size>32000000 ||
       llama_vocab_n_tokens(llama_model_get_vocab(model))!=x7::handoff::vocab) return {};
    X7HandoffResult result{};
    clear_state();
    try {
        const auto start=x7::handoff::clockMs();
        std::istringstream input(std::string(reinterpret_cast<const char *>(data),size));
        auto ids=x7::fixture(3);
        x7::handoff::Prefix state(input,ids);
        x7::handoff::Replay test(ctx);
        result=test.test(state,ids,x7::handoff::clockMs()-start);
    } catch(const std::exception &) {}
    clear_state();
    return result;
}
#endif
