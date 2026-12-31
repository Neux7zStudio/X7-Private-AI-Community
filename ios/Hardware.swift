import CoreML
import Foundation
import Metal
import os

struct Trial: Codable, Identifiable {
    var id: String { gpu ? "Metal" : "CPU · \(threads) hilos" }
    let gpu: Bool
    let threads: Int32
    let batch: Int32
    let firstMs: Double
    let tokensPerSecond: Double
    let correct: Int32
    let layers: Int32
    let scoreMs: Double

    init(gpu: Bool, threads: Int32, batch: Int32, result: X7Result) {
        self.gpu = gpu
        self.threads = threads
        self.batch = batch
        firstMs = result.first_ms
        tokensPerSecond = result.tokens_per_second
        layers = result.gpu_layers
        correct = result.correct
        scoreMs = x7_score(result)
    }

    var valid: Bool {
        scoreMs > 0 && scoreMs.isFinite && (28...34).contains(correct) &&
            (layers > 0) == gpu && (1...4).contains(threads) && (1...8).contains(batch)
    }
}

struct Profile: Codable {
    static var key: String {
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? ""
        return version + "|" + ProcessInfo.processInfo.operatingSystemVersionString + "|" +
            (MTLCreateSystemDefaultDevice()?.name ?? "") + "|" + Model.digest + "|3"
    }
    var key = Self.key
    var date = ISO8601DateFormatter().string(from: Date())
    var graphics = MTLCreateSystemDefaultDevice()?.name ?? ""
    var cores = ProcessInfo.processInfo.processorCount
    var ram = ProcessInfo.processInfo.physicalMemory
    var available = os_proc_available_memory()
    var neural = "Sin medición"
    var trials: [Trial] = []
    var allowGPU = true
    var note = ""
    var verified = false
    var best: Trial? {
        trials.filter { $0.valid && (!$0.gpu || allowGPU) }.min { $0.scoreMs < $1.scoreMs }
    }
    var engine: String { best?.gpu == true ? "GPU · Metal" : "CPU" }
    var threads: (Int32, Int32) {
        if Self.limited { return (2, 4) }
        return (best?.threads ?? 2, best?.batch ?? 4)
    }
    static var limited: Bool {
        let info = ProcessInfo.processInfo
        return info.isLowPowerModeEnabled || info.thermalState.rawValue >= ProcessInfo.ThermalState.serious.rawValue
    }

    static func probeNeural() async -> String {
        guard MLComputeDevice.allComputeDevices.contains(where: {
            if case .neuralEngine = $0 { return true }
            return false
        }) else { return "Core ML no detectó un Neural Engine." }
        guard let url = Bundle.main.url(forResource: "Projection", withExtension: "mlmodelc")
        else { return "Falta la prueba de Core ML." }
        do {
            let config = MLModelConfiguration()
            config.computeUnits = .cpuAndNeuralEngine
            let plan = try await MLComputePlan.load(contentsOf: url, configuration: config)
            guard case .neuralNetwork(let net) = plan.modelStructure,
                  let layer = net.layers.first, let usage = plan.deviceUsage(for: layer),
                  case .neuralEngine = usage.preferred else {
                return "Core ML no ha asignado la prueba al Neural Engine."
            }
            let network = try await MLModel.load(contentsOf: url, configuration: config)
            let input = try MLMultiArray(shape: [128,8,8], dataType: .float32)
            for i in 0..<input.count {
                input[i] = NSNumber(value: Float(i * 3 % 17 - 8) / 32)
            }
            let features = try MLDictionaryFeatureProvider(dictionary: ["input": MLFeatureValue(multiArray: input)])
            var elapsed: UInt64 = 0
            for i in 0...5 {
                let start = DispatchTime.now().uptimeNanoseconds
                let result = try await network.prediction(from: features)
                if i > 0 { elapsed += DispatchTime.now().uptimeNanoseconds - start }
                guard let output = result.featureValue(for: "output")?.multiArrayValue, output.count == input.count
                else { return "Salida no válida." }
                for j in stride(from: 0, to: input.count, by: 31) {
                    var sum = 0
                    for k in 0..<128 {
                        let value = (k * 64 + j % 64) * 3 % 17 - 8
                        let weight = (j / 64 * 128 + k) * 7 % 15 - 7
                        sum += value * weight
                    }
                    guard abs(output[j].doubleValue - Double(sum) / 1024) < 0.005 else {
                        return "Core ML no superó la validación."
                    }
                }
            }
            let ms = String(format: "%.3f", locale: Locale(identifier: "es_ES"), Double(elapsed) / 5e6)
            return "Neural Engine preferido por Core ML · \(ms) ms"
        } catch { return "Neural Engine detectado. Prueba no disponible." }
    }
}
