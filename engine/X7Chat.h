#pragma once
#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct {
    const char *id;
    const char *name;
    const char *hint;
    const char *prompt;
} X7Skill;

/** Number of built-in skills. */
int32_t x7_skill_count(void);

/** Copies the skill at index into out. Returns false when the index is out of range. */
bool x7_skill(int32_t index, X7Skill *out);

/** Builds the Qwen chat prompt: system message (with optional custom instructions and
    active skill), history and query.
    instructions and skill_prompt may be NULL; questions and answers are arrays of `turns`
    C strings and may be NULL when turns is 0.
    Returns the prompt size in bytes without the NUL terminator; out is NUL-terminated
    whenever capacity is greater than the returned size. */
int32_t x7_chat_prompt(char *out, int32_t capacity, const char *instructions, const char *skill_prompt,
                       const char *const *questions, const char *const *answers, int32_t turns,
                       const char *query);

/** Splits a model answer into its reasoning and visible parts.
    reasoning and visible receive NUL-terminated strings and may be NULL to query sizes.
    Returns 0 when both parts fit their capacity, otherwise the largest required size
    (without NUL) among the parts that did not fit. */
int32_t x7_split_reasoning(const char *answer, char *reasoning, int32_t reasoning_capacity,
                           char *visible, int32_t visible_capacity);

/** Writes up to `max` locally computed follow-up suggestions into out separated by '\n',
    with no trailing separator. Returns the size in bytes without the NUL terminator;
    0 means there are no suggestions. */
int32_t x7_followups(const char *answer, char *out, int32_t capacity, int32_t max);

#ifdef __cplusplus
}
#endif
