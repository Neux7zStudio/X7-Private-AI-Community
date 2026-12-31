#pragma once
#include <stdbool.h>
#include <stdint.h>
#include "X7Chat.h"
#if defined(__APPLE__)
#include "../voice/X7Voice.h"
#include "../privacy/X7Review.h"
#endif

#ifdef __cplusplus
extern "C" {
#endif

typedef struct {
    double first_ms;
    double tokens_per_second;
    int32_t correct;
    int32_t gpu_layers;
} X7Result;

typedef struct {
    int32_t bytes, steps, correct, matches, first_match;
    double restore_ms, decode_ms, reference_ms, cosine;
} X7HandoffResult;

#if defined(__APPLE__)
X7HandoffResult x7_test_handoff(const uint8_t * data, int32_t size);
#endif

typedef bool (*X7Stream)(const char *, int32_t, void *);
const char * x7_gpu(void);
bool x7_open(const char * path, bool gpu);
void x7_clear(void);
void x7_close(void);
void x7_interrupt(bool cancel);
int32_t x7_count(const char * prompt, int32_t size);
int32_t x7_generate(const char * prompt, int32_t size, int32_t limit, int32_t threads,
                    int32_t batch_threads, X7Stream stream, void * user);
int32_t x7_generate_image(const char * prompt, int32_t size, const char * projector,
                          const uint8_t * rgb, int32_t width, int32_t height, int32_t limit,
                          int32_t threads, int32_t batch_threads, X7Stream stream, void * user);
X7Result x7_measure(int32_t threads, int32_t batch_threads);
double x7_score(X7Result result);

#ifdef __cplusplus
}
#endif
