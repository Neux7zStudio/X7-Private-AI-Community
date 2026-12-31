#include "X7Engine.h"
#include <jni.h>
#include <string>

namespace {
struct Receiver {
    JNIEnv * env;
    jobject stream;
    jmethodID method;
};

bool send_bytes(const char * piece, int32_t n, void * context) {
    auto * receiver = static_cast<Receiver *>(context);
    auto env = receiver->env;
    auto bytes = env->NewByteArray(n);
    if (!bytes) return false;
    env->SetByteArrayRegion(bytes, 0, n, reinterpret_cast<const jbyte *>(piece));
    env->CallVoidMethod(receiver->stream, receiver->method, bytes);
    env->DeleteLocalRef(bytes);
    return !env->ExceptionCheck();
}

std::string read_input(JNIEnv * env, jbyteArray text) {
    const auto size = env->GetArrayLength(text);
    if (size <= 0 || size > 200000) return {};
    std::string input(size, '\0');
    env->GetByteArrayRegion(text, 0, size, reinterpret_cast<jbyte *>(input.data()));
    return input;
}
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_x7_privateai_Engine_open(JNIEnv * env, jobject, jstring path, jboolean gpu) {
    const char * filename = env->GetStringUTFChars(path, nullptr);
    if (!filename) return JNI_FALSE;
    bool ok = x7_open(filename, gpu);
    env->ReleaseStringUTFChars(path, filename);
    return ok;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_x7_privateai_Engine_gpu(JNIEnv * env, jobject) {
    return env->NewStringUTF(x7_gpu());
}

extern "C" JNIEXPORT jdoubleArray JNICALL
Java_com_x7_privateai_Engine_measure(JNIEnv * env, jobject, jint threads, jint batch) {
    const auto result = x7_measure(threads, batch);
    jdouble values[] = {result.first_ms, result.tokens_per_second, double(result.correct),
                        double(result.gpu_layers), x7_score(result)};
    auto data = env->NewDoubleArray(5);
    if (data) env->SetDoubleArrayRegion(data, 0, 5, values);
    return data;
}

extern "C" JNIEXPORT void JNICALL
Java_com_x7_privateai_Engine_interrupt(JNIEnv *, jobject, jboolean value) { x7_interrupt(value); }

extern "C" JNIEXPORT void JNICALL
Java_com_x7_privateai_Engine_clear(JNIEnv *, jobject) { x7_clear(); }

extern "C" JNIEXPORT void JNICALL
Java_com_x7_privateai_Engine_close(JNIEnv *, jobject) { x7_close(); }

extern "C" JNIEXPORT jint JNICALL
Java_com_x7_privateai_Engine_count(JNIEnv * env, jobject, jbyteArray prompt) {
    auto input = read_input(env, prompt);
    return x7_count(input.data(), input.size());
}

extern "C" JNIEXPORT jint JNICALL
Java_com_x7_privateai_Engine_generate(JNIEnv * env, jobject, jbyteArray prompt,
                                     jint limit, jint threads, jint batch_threads, jobject stream) {
    auto input = read_input(env, prompt);
    auto method = env->GetMethodID(env->GetObjectClass(stream), "emit", "([B)V");
    if (!method) return -1;
    Receiver receiver{env, stream, method};
    return x7_generate(input.data(), input.size(), limit, threads, batch_threads, send_bytes, &receiver);
}

#include <cstdint>
#include <vector>

extern "C" JNIEXPORT jint JNICALL
Java_com_x7_privateai_Engine_generateImage(JNIEnv * env, jobject, jbyteArray prompt, jstring projector,
                                           jbyteArray rgb, jint width, jint height, jint limit,
                                           jint threads, jint batch_threads, jobject stream) {
    if (!rgb || !projector || width < 1 || height < 1 || width > 1024 || height > 1024 ||
        env->GetArrayLength(rgb) != 3 * width * height) return -4;
    auto input = read_input(env, prompt);
    auto method = env->GetMethodID(env->GetObjectClass(stream), "emit", "([B)V");
    if (!method) return -1;
    std::vector<uint8_t> pixels(3 * width * height);
    env->GetByteArrayRegion(rgb, 0, pixels.size(), reinterpret_cast<jbyte *>(pixels.data()));
    const char * path = env->GetStringUTFChars(projector, nullptr);
    if (!path) return -4;
    Receiver receiver{env, stream, method};
    int rc = x7_generate_image(input.data(), input.size(), path, pixels.data(), width, height,
                               limit, threads, batch_threads, send_bytes, &receiver);
    env->ReleaseStringUTFChars(projector, path);
    return rc;
}

namespace {

std::string read_jstring(JNIEnv * env, jstring text) {
    if (text == nullptr) return {};
    const char * chars = env->GetStringUTFChars(text, nullptr);
    std::string result = chars != nullptr ? chars : "";
    if (chars != nullptr) env->ReleaseStringUTFChars(text, chars);
    return result;
}

// NewStringUTF expects modified UTF-8: supplementary code points as surrogate pairs.
std::string modified_utf8(const std::string & text) {
    std::string out;
    out.reserve(text.size());
    size_t i = 0;
    while (i < text.size()) {
        const unsigned char c = static_cast<unsigned char>(text[i]);
        if (c < 0x80) { out.push_back(text[i]); ++i; continue; }
        uint32_t code = 0;
        int extra = 0;
        if ((c & 0xE0) == 0xC0) { code = c & 0x1F; extra = 1; }
        else if ((c & 0xF0) == 0xE0) { code = c & 0x0F; extra = 2; }
        else if ((c & 0xF8) == 0xF0) { code = c & 0x07; extra = 3; }
        if (extra == 0 || i + static_cast<size_t>(extra) >= text.size()) {
            out.push_back(text[i]); ++i; continue;
        }
        bool valid = true;
        for (int k = 1; k <= extra; ++k) {
            const unsigned char b = static_cast<unsigned char>(text[i + static_cast<size_t>(k)]);
            if ((b & 0xC0) != 0x80) { valid = false; break; }
            code = (code << 6) | (b & 0x3F);
        }
        if (!valid) { out.push_back(text[i]); ++i; continue; }
        i += static_cast<size_t>(extra) + 1;
        if (code < 0x10000) {
            if (code < 0x800) {
                out.push_back(static_cast<char>(0xC0 | (code >> 6)));
                out.push_back(static_cast<char>(0x80 | (code & 0x3F)));
            } else {
                out.push_back(static_cast<char>(0xE0 | (code >> 12)));
                out.push_back(static_cast<char>(0x80 | ((code >> 6) & 0x3F)));
                out.push_back(static_cast<char>(0x80 | (code & 0x3F)));
            }
        } else {
            const uint32_t value = code - 0x10000;
            for (uint32_t surrogate : {0xD800u | (value >> 10), 0xDC00u | (value & 0x3FF)}) {
                out.push_back(static_cast<char>(0xE0 | (surrogate >> 12)));
                out.push_back(static_cast<char>(0x80 | ((surrogate >> 6) & 0x3F)));
                out.push_back(static_cast<char>(0x80 | (surrogate & 0x3F)));
            }
        }
    }
    return out;
}

jstring to_jstring(JNIEnv * env, const std::string & text) {
    auto converted = modified_utf8(text);
    return env->NewStringUTF(converted.c_str());
}

}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_x7_privateai_Engine_chatPrompt(JNIEnv * env, jobject, jstring instructions, jstring skill,
                                        jobjectArray questions, jobjectArray answers, jstring query) {
    const auto extra = read_jstring(env, instructions);
    const auto skillPrompt = read_jstring(env, skill);
    const auto question = read_jstring(env, query);
    const jsize count = questions == nullptr ? 0 : env->GetArrayLength(questions);
    std::vector<std::string> q;
    std::vector<std::string> a;
    q.reserve(static_cast<size_t>(count));
    a.reserve(static_cast<size_t>(count));
    for (jsize i = 0; i < count; ++i) {
        q.push_back(read_jstring(env, static_cast<jstring>(env->GetObjectArrayElement(questions, i))));
        a.push_back(answers == nullptr || i >= env->GetArrayLength(answers)
            ? std::string()
            : read_jstring(env, static_cast<jstring>(env->GetObjectArrayElement(answers, i))));
    }
    std::vector<const char *> qp(q.size());
    std::vector<const char *> ap(a.size());
    for (size_t i = 0; i < q.size(); ++i) {
        qp[i] = q[i].c_str();
        ap[i] = a[i].c_str();
    }
    const char * extraPtr = extra.empty() ? nullptr : extra.c_str();
    const char * skillPtr = skillPrompt.empty() ? nullptr : skillPrompt.c_str();
    const char * questionPtr = question.empty() ? nullptr : question.c_str();
    const char ** qpPtr = qp.empty() ? nullptr : qp.data();
    const char ** apPtr = ap.empty() ? nullptr : ap.data();
    const auto turns = static_cast<int32_t>(qp.size());
    const int32_t needed = x7_chat_prompt(nullptr, 0, extraPtr, skillPtr, qpPtr, apPtr, turns, questionPtr);
    std::string buffer(static_cast<size_t>(needed > 0 ? needed : 0) + 1, '\0');
    x7_chat_prompt(buffer.data(), needed + 1, extraPtr, skillPtr, qpPtr, apPtr, turns, questionPtr);
    return to_jstring(env, buffer.c_str());
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_x7_privateai_Engine_splitReasoning(JNIEnv * env, jobject, jstring answer) {
    const auto text = read_jstring(env, answer);
    const int32_t needed = x7_split_reasoning(text.c_str(), nullptr, 0, nullptr, 0);
    std::string reasoning(static_cast<size_t>(needed > 0 ? needed : 0) + 1, '\0');
    std::string visible(static_cast<size_t>(needed > 0 ? needed : 0) + 1, '\0');
    x7_split_reasoning(text.c_str(), reasoning.data(), needed + 1, visible.data(), needed + 1);
    auto array = env->NewObjectArray(2, env->FindClass("java/lang/String"), nullptr);
    env->SetObjectArrayElement(array, 0, to_jstring(env, reasoning.c_str()));
    env->SetObjectArrayElement(array, 1, to_jstring(env, visible.c_str()));
    return array;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_x7_privateai_Engine_followUps(JNIEnv * env, jobject, jstring answer, jint max) {
    const auto text = read_jstring(env, answer);
    const auto limit = max < 0 ? 0 : (max > 16 ? 16 : max);
    const int32_t needed = x7_followups(text.c_str(), nullptr, 0, limit);
    std::string buffer(static_cast<size_t>(needed > 0 ? needed : 0) + 1, '\0');
    if (needed > 0) x7_followups(text.c_str(), buffer.data(), needed + 1, limit);
    std::vector<std::string> items;
    if (needed > 0) {
        size_t start = 0;
        while (start < buffer.size()) {
            const size_t newline = buffer.find('\n', start);
            if (newline == std::string::npos) { items.push_back(buffer.substr(start)); break; }
            items.push_back(buffer.substr(start, newline - start));
            start = newline + 1;
        }
    }
    auto array = env->NewObjectArray(static_cast<jsize>(items.size()),
        env->FindClass("java/lang/String"), nullptr);
    for (size_t i = 0; i < items.size(); ++i) {
        env->SetObjectArrayElement(array, i, to_jstring(env, items[i]));
    }
    return array;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_x7_privateai_Engine_skills(JNIEnv * env, jobject) {
    const auto count = x7_skill_count();
    auto strings = env->FindClass("java/lang/String");
    auto array = env->NewObjectArray(count, env->FindClass("[Ljava/lang/String;"), nullptr);
    for (int32_t i = 0; i < count; ++i) {
        X7Skill skill;
        if (!x7_skill(i, &skill)) break;
        auto row = env->NewObjectArray(4, strings, nullptr);
        env->SetObjectArrayElement(row, 0, to_jstring(env, skill.id));
        env->SetObjectArrayElement(row, 1, to_jstring(env, skill.name));
        env->SetObjectArrayElement(row, 2, to_jstring(env, skill.hint));
        env->SetObjectArrayElement(row, 3, to_jstring(env, skill.prompt));
        env->SetObjectArrayElement(array, i, row);
    }
    return array;
}
