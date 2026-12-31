#pragma once
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif

#if defined(__APPLE__)
__attribute__((visibility("default")))
#endif
int32_t x7_dictate(const char * path, const int16_t * samples, int32_t count, char * text, int32_t size,
                   const char * preferred);

#ifdef __cplusplus
}
#endif
