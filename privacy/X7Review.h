#pragma once
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

int32_t x7_review(const uint8_t *text, int32_t size, const uint8_t *terms, int32_t termSize,
                  uint8_t *output, int32_t capacity);

#ifdef __cplusplus
}
#endif
