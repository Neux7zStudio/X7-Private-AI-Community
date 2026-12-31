#include <android/NeuralNetworks.h>
#include <jni.h>
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <memory>
#include <string>
#include <vector>

namespace {
double test_device(const ANeuralNetworksDevice * device) {
    constexpr uint32_t channels = 128, pixels = 64;
    const uint32_t image[] = {1, 8, 8, channels};
    const uint32_t kernel[] = {channels, 1, 1, channels};
    const ANeuralNetworksOperandType tensor{ANEURALNETWORKS_TENSOR_QUANT8_ASYMM, 4, image, 1.f / 32, 128};
    const ANeuralNetworksOperandType filters{ANEURALNETWORKS_TENSOR_QUANT8_ASYMM, 4, kernel, 1.f / 32, 128};
    const ANeuralNetworksOperandType offsets{ANEURALNETWORKS_TENSOR_INT32, 1, &channels, 1.f / 1024, 0};
    const ANeuralNetworksOperandType scalar{ANEURALNETWORKS_INT32, 0, nullptr, 0, 0};
    const ANeuralNetworksOperandType output{ANEURALNETWORKS_TENSOR_QUANT8_ASYMM, 4, image, 1.f / 16, 128};
    std::vector<uint8_t> in(channels * pixels), weights(channels * channels), out(in.size());
    std::vector<int32_t> bias(channels);
    for (size_t i = 0; i < in.size(); ++i) in[i] = 120 + (i * 3) % 17;
    for (size_t i = 0; i < weights.size(); ++i) weights[i] = 121 + (i * 7) % 15;
    int32_t padding = ANEURALNETWORKS_PADDING_SAME, stride = 1, activation = ANEURALNETWORKS_FUSED_NONE;
    ANeuralNetworksModel * m = nullptr;
    if (ANeuralNetworksModel_create(&m)) return -1;
    std::unique_ptr<ANeuralNetworksModel, decltype(&ANeuralNetworksModel_free)> model(m, ANeuralNetworksModel_free);
    for (auto type : {tensor, filters, offsets, scalar, scalar, scalar, output})
        if (ANeuralNetworksModel_addOperand(m, &type)) return -1;
    uint32_t args[] = {0, 1, 2, 3, 4, 4, 5};
    uint32_t result = 6;
    if (ANeuralNetworksModel_setOperandValue(m, 1, weights.data(), weights.size()) ||
        ANeuralNetworksModel_setOperandValue(m, 2, bias.data(), channels * sizeof(int32_t)) ||
        ANeuralNetworksModel_setOperandValue(m, 3, &padding, sizeof(padding)) ||
        ANeuralNetworksModel_setOperandValue(m, 4, &stride, sizeof(stride)) ||
        ANeuralNetworksModel_setOperandValue(m, 5, &activation, sizeof(activation)) ||
        ANeuralNetworksModel_addOperation(m, ANEURALNETWORKS_CONV_2D, 7, args, 1, &result) ||
        ANeuralNetworksModel_identifyInputsAndOutputs(m, 1, args, 1, &result) ||
        ANeuralNetworksModel_finish(m)) return -1;
    bool supported = false;
    if (ANeuralNetworksModel_getSupportedOperationsForDevices(m, &device, 1, &supported) || !supported) return -1;
    ANeuralNetworksCompilation * c = nullptr;
    if (ANeuralNetworksCompilation_createForDevices(m, &device, 1, &c)) return -1;
    std::unique_ptr<ANeuralNetworksCompilation, decltype(&ANeuralNetworksCompilation_free)> compilation(
        c, ANeuralNetworksCompilation_free);
    if (ANeuralNetworksCompilation_finish(c)) return -1;
    double elapsed = 0;
    for (int i = 0; i <= 5; ++i) {
        ANeuralNetworksExecution * e = nullptr;
        if (ANeuralNetworksExecution_create(c, &e)) return -1;
        std::unique_ptr<ANeuralNetworksExecution, decltype(&ANeuralNetworksExecution_free)> execution(
            e, ANeuralNetworksExecution_free);
        std::fill(out.begin(), out.end(), 0);
        if (ANeuralNetworksExecution_setInput(e, 0, nullptr, in.data(), in.size()) ||
            ANeuralNetworksExecution_setOutput(e, 0, nullptr, out.data(), out.size())) return -1;
        auto start = std::chrono::steady_clock::now();
        if (ANeuralNetworksExecution_compute(e)) return -1;
        if (i) elapsed += std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - start).count();
        for (size_t j = 0; j < out.size(); ++j) {
            int sum = 0;
            for (size_t k = 0; k < channels; ++k)
                sum += (in[(j / channels) * channels + k] - 128) * (weights[(j % channels) * channels + k] - 128);
            if (std::abs(int(out[j]) - 128 - std::round(sum / 64.0)) > 1) return -1;
        }
    }
    return elapsed / 5;
}
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_x7_privateai_Engine_neural(JNIEnv * env, jobject) {
    std::string description;
    uint32_t count = 0;
    if (!ANeuralNetworks_getDeviceCount(&count)) {
        for (uint32_t i = 0; i < count; ++i) {
            ANeuralNetworksDevice * device = nullptr;
            int32_t type = 0;
            const char * name = nullptr;
            if (ANeuralNetworks_getDevice(i, &device) || ANeuralNetworksDevice_getType(device, &type) ||
                type != ANEURALNETWORKS_DEVICE_ACCELERATOR || ANeuralNetworksDevice_getName(device, &name)) continue;
            const double ms = test_device(device);
            char line[160];
            if (ms > 0) std::snprintf(line, sizeof(line), "%.96s  ·  %.3f ms", name, ms);
            else std::snprintf(line, sizeof(line), "%.96s  ·  sin validar", name);
            if (!description.empty()) description += "\n";
            description += line;
        }
    }
    return env->NewStringUTF(description.c_str());
}
