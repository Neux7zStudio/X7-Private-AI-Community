import CoreML
import Foundation
import CryptoKit
import os

struct HandoffReport: Codable {
    var metalFirst: Bool?
    var gpuRate: Double?
    var gpuFirstMs: Double?
    var gpuHits: Int?
    var bytes: Int
    var steps: Int
    var correct: Int
    var matches: Int
    var first: Bool
    var cosine: Double
    var openMs: Double
    var restoreMs: Double
    var decodeMs: Double
    var referenceMs: Double
}

struct NeuralReport: Codable {
    var deferredAt: String?
    var deferredReason: String?
    var handoff: HandoffReport?
    var promptMs: Double?
    var exportMs: Double?
    var promptCorrect: Bool?
    var date = ISO8601DateFormatter().string(from: Date())
    var status = "Preparando"
    var failedStep: String?
    var failure: String?
    var version = "2317cc1398dda8f29cb5927b42701cb197be0541"
    var stages = [String: [String: Int]]()
    var firstMs = [Double]()
    var validationMs: Double?
    var freeCorrect: Int?
    var seriesPrefixMs: [Double]?
    var seriesDecodeMs: [Double]?
    var seriesHits: Int?
    var compilerMs: Double?
    var strategy: String? = "layer-streaming"
    var decodeMs = [Double]()
    var correct = 0
    var evaluated = 0
    var verified = false
    var loaded = 0
    var complete = false
    var times = [String:Double]()
    var remaining = [Int]()
    var speed: Double {
        let times = seriesDecodeMs ?? decodeMs
        return times.isEmpty ? 0 : Double(times.count) * 1000 / times.reduce(0,+)
    }
}

enum NeuralError: Error {
    case files, format, nonfinite, interrupted
}

@available(iOS 18.0, macOS 15.0, *)
final class NeuralQwen {
    static let series: [Int] = [248045,846,198,34944,86558,1147,31786,27594,637,29226,233935,13,16932,4897,2398,67075,384,66952,374,63275,13,248046,198,248045,74455,198,248068,271,248069,271,16,11,220,17,11,220,18,11,220,19,11,220,20,11,220,21,11,220,22,11,220,23,11,220,24,11,220,16,15,11,220,16,16,11,220,16,17,11,220,16,18,11,220,16,19,11,220,16,20,11,220,16,21,11,220,16,22,11,220,16,23,11,220,16,24,11,220,17,15]
    static let copy: [Int] = [248045,846,198,6374,42600,401,55285,1477,220,19,17,16,13,5851,45291,200974,637,42600,13,248046,198,248045,74455,198,248068,271,248069,271,19,17,16]
    static let retrieval = [248045,846,198,13386,428,4292,29624,5915,162193,85072,24540,13,3851,401,211840,176746,1147,58792,220,18,23,20,24,17,21,13,3851,401,58216,176746,1147,58792,220,22,17,24,19,20,16,13,3851,401,91616,176746,1147,58792,220,19,16,18,21,23,17,13,5851,45291,13138,2398,83425,156941,12513,428,401,1147,58792,1538,179653,264,58216,13,248046,198,248045,74455,198,248068,271,248069,271,22,17,24,19,20,16]
    static let compact = URL.cachesDirectory.appendingPathComponent("X7QwenRow", isDirectory: true)
    static var directory: URL {
        if FileManager.default.fileExists(atPath: compact.appendingPathComponent("head.mlmodelc/weights/weight.bin").path) {
            return compact
        }
        return URL.cachesDirectory.appendingPathComponent("X7QwenANE", isDirectory: true)
    }
    static let record = URL.cachesDirectory.appendingPathComponent("X7Neural.json")
    static var installed: Bool {
        FileManager.default.fileExists(atPath: directory.appendingPathComponent("embedding.bin").path) &&
        FileManager.default.fileExists(atPath: directory.appendingPathComponent("head.mlmodelc/weights/weight.bin").path)
    }

    private let folder: URL
    private var resident = [Int:MLModel]()
    private var sessionStates = [Int:MLState]()
    private var keepWeights: Bool { span == 128 }
    private var report = NeuralReport()
    private let record: URL
    private let update: (String) -> Void
    private struct Rows {
        let start: Int
        let count: Int
        let k: MLMultiArray
        let v: MLMultiArray
    }
    private var rows = [Int:[Rows]]()
    private var convolution = [Int:MLMultiArray]()
    private var recurrence = [Int:MLMultiArray]()
    private var position = 0
    private var table = Data()
    private var scales = Data()
    private var cosines: MLMultiArray
    private var sines: MLMultiArray
    private var mask: MLMultiArray
    private var active: MLMultiArray
    private let span: Int

    init(folder: URL, record: URL, update: @escaping (String) -> Void) throws {
        self.folder = folder
        self.record = record
        self.update = update
        self.cosines = try Self.zeros([1,1,8,64])
        self.sines = try Self.zeros([1,1,8,64])
        self.span = ["X7QwenRow","QwenSpec"].contains(folder.lastPathComponent) ? 128 : 16384
        self.mask = try Self.zeros([1,1,32,NSNumber(value: span)])
        self.active = try Self.zeros([1,8,1])
        if keepWeights { report.strategy = "int4-dual-128" }
    }

    private static func zeros(_ shape: [NSNumber]) throws -> MLMultiArray {
        let a = try MLMultiArray(shape: shape, dataType: .float16)
        memset(a.dataPointer, 0, a.count * 2)
        return a
    }

    private static func ptr(_ array: MLMultiArray) -> UnsafeMutablePointer<Float16> {
        array.dataPointer.assumingMemoryBound(to: Float16.self)
    }

    private static func time() -> Double {
        Double(DispatchTime.now().uptimeNanoseconds) / 1e6
    }

    private func checkpoint(_ value: String) throws {
        report.status = value
        #if os(iOS)
        report.remaining.append(Int(os_proc_available_memory()))
        #endif
        try JSONEncoder().encode(report).write(to: record, options: .atomic)
        update(value)
        if Task.isCancelled { throw NeuralError.interrupted }
    }

    private func verifyFiles(_ url: URL) throws {
        let manifest = try JSONDecoder().decode([String:String].self, from: Data(contentsOf: url))
        guard manifest.count == 43 else { throw NeuralError.files }
        let base = folder.resolvingSymlinksInPath().path + "/"
        for path in manifest.keys.sorted() {
            if Task.isCancelled { throw NeuralError.interrupted }
            let item = folder.appendingPathComponent(path).resolvingSymlinksInPath()
            guard item.path.hasPrefix(base) else { throw NeuralError.files }
            let file = try FileHandle(forReadingFrom: item)
            defer { try? file.close() }
            var hash = SHA256()
            while try autoreleasepool(invoking: { () throws -> Bool in
                guard let block = try file.read(upToCount: 4194304), !block.isEmpty else { return false }
                hash.update(data: block)
                return true
            }) {}
            guard hash.finalize().map({ String(format: "%02x",$0) }).joined() == manifest[path] else {
                throw NeuralError.files
            }
        }
        table = try Data(contentsOf: folder.appendingPathComponent("embedding.bin"), options: .alwaysMapped)
        scales = try Data(contentsOf: folder.appendingPathComponent("embedding.scales"), options: .alwaysMapped)
        guard table.count == 248320 * 2560, scales.count == 248320 * 4 else { throw NeuralError.format }
    }

    private func inspect(_ url: URL, _ config: MLModelConfiguration, _ name: String) async throws {
        let plan = try await MLComputePlan.load(contentsOf: url, configuration: config)
        guard case .program(let program) = plan.modelStructure,
              let function = program.functions[config.functionName ?? "main"] ?? program.functions.values.first else {
            throw NeuralError.format
        }
        var counts = [String:Int]()
        for op in function.block.operations {
            guard op.operatorName != "const" else { continue }
            let target: String
            switch plan.deviceUsage(for: op)?.preferred {
            case .neuralEngine: target = "ane"
            case .cpu: target = "cpu"
            case .gpu: target = "gpu"
            default: target = "unknown"
            }
            counts[target, default: 0] += 1
            let opName = op.operatorName.split(separator: ".").last.map(String.init) ?? op.operatorName
            if ["linear","matmul","conv","softmax","reduce_mean"].contains(opName) {
                counts[target + "_" + opName, default: 0] += 1
            }
        }
        report.stages[name] = counts
    }

    private func load(_ index: Int, single: Bool = false) async throws -> MLModel {
        let specialized = keepWeights && single && index < 8
        let key = specialized ? index + 10 : index
        if let model = resident[key] { return model }
        let start = Self.time()
        let name = index == 9 ? "head" : "part\(index)"
        let file = folder.appendingPathComponent(name + ".mlmodelc")
        let config = MLModelConfiguration()
        config.computeUnits = .cpuAndNeuralEngine
        config.functionName = index == 9 ? "main" : (specialized ? "decode" : "step")
        let planName = specialized ? "token\(index)" : name
        if report.stages[planName] == nil {
            let phase = specialized ? "token" : "lectura"
            try checkpoint("Analizando \(phase) · \(index + 1) de \(specialized ? 8 : 10)")
            do { try await inspect(file, config, planName) }
            catch { report.stages[planName] = ["unavailable":1] }
            try checkpoint("Cargando \(phase) · \(index + 1) de \(specialized ? 8 : 10)")
        }
        let model = try await MLModel.load(contentsOf: file, configuration: config)
        report.compilerMs = (report.compilerMs ?? 0) + Self.time() - start
        if keepWeights { resident[key] = model }
        report.loaded = max(report.loaded,index+1)
        return model
    }

    private func reset() {
        position = 0
        sessionStates.removeAll()
        rows.removeAll()
        convolution.removeAll()
        recurrence.removeAll()
    }

    private func inputs(_ tokens: ArraySlice<Int>) throws -> MLMultiArray {
        guard !tokens.isEmpty, tokens.count <= 8, position + tokens.count <= 128 else { throw NeuralError.format }
        let hidden = try Self.zeros([1,8,2560])
        let dst = Self.ptr(hidden)
        try table.withUnsafeBytes { bytes in
            try scales.withUnsafeBytes { scaleBytes in
                for (i,id) in tokens.enumerated() {
                    guard (0..<248320).contains(id) else { throw NeuralError.format }
                    let row = bytes.bindMemory(to: Int8.self).baseAddress! + id * 2560
                    let scale = scaleBytes.loadUnaligned(fromByteOffset: id * 4, as: Float.self)
                    for j in 0..<2560 { dst[i * 2560 + j] = Float16(Float(row[j]) * scale) }
                }
            }
        }
        return hidden
    }

    private func configure(_ count: Int) {
        for i in 0..<8 {
            Self.ptr(active)[i] = i < count ? 1 : 0
            for j in 0..<64 {
                let angle = Double(position + i) / pow(10000000.0, Double(j % 32) / 32.0)
                Self.ptr(cosines)[i*64+j] = Float16(cos(angle))
                Self.ptr(sines)[i*64+j] = Float16(sin(angle))
            }
            let length = position + min(i+1,count)
            for head in 0..<4 {
                let target = Self.ptr(mask) + ((head*8 + i) * span)
                target.update(repeating: 0, count: length)
                (target + length).update(repeating: -10000, count: span - length)
            }
        }
    }

    private func feature(_ outputs: MLFeatureProvider, _ key: String, _ count: Int) throws -> MLMultiArray {
        guard let a = outputs.featureValue(for: key)?.multiArrayValue, a.dataType == .float16, a.count == count else {
            throw NeuralError.format
        }
        var stride = 1
        for axis in a.shape.indices.reversed() {
            if a.shape[axis].intValue > 1 && a.strides[axis].intValue != stride {
                let packed = try Self.zeros(a.shape)
                a.transfer(to: packed)
                return packed
            }
            stride *= a.shape[axis].intValue
        }
        return a
    }

    private func insert(_ keys: MLMultiArray, _ values: MLMultiArray, in state: MLState, count: Int) {
        let kp = Self.ptr(keys), vp = Self.ptr(values)
        state.withMultiArray(for: "keys0") { array in
            let ptr = Self.ptr(array)
            let sh = array.strides[1].intValue, sc = array.strides[2].intValue, st = array.strides[3].intValue
            for g in 0..<4 {
                for j in 0..<256 {
                    for i in 0..<count { ptr[g*sh + j*sc + (position+i)*st] = kp[(g*8+i)*256+j] }
                }
            }
        }
        state.withMultiArray(for: "values0") { array in
            let ptr = Self.ptr(array)
            let sh = array.strides[1].intValue, st = array.strides[2].intValue, sc = array.strides[3].intValue
            for g in 0..<4 {
                for i in 0..<count {
                    for j in 0..<256 { ptr[g*sh + (position+i)*st + j*sc] = vp[(g*8+i)*256+j] }
                }
            }
        }
    }

    private func layer(_ index: Int, hidden: inout [MLMultiArray], length: Int) async throws {
        let single = length == 1 && keepWeights && index < 8
        let model = try await load(index, single: single)
        let offset = position
        let stateKey = single ? index + 10 : index
        let current = sessionStates[stateKey]
        let state = index == 0 ? nil : (current ?? model.makeState())
        if keepWeights { sessionStates[stateKey] = state }
        if current == nil, let state, let previous = rows[index-1] {
            for row in previous where row.start < offset {
                position = row.start
                insert(row.k, row.v, in: state, count: row.count)
            }
        }
        for batch in hidden.indices {
            if Task.isCancelled { throw NeuralError.interrupted }
            position = offset + batch * 8
            let count = min(8, length - batch * 8)
            if hidden.count > 1 || index == 0 { configure(count) }
            let start = Self.time()
            var args: [String:MLMultiArray] = ["h":hidden[batch],"cos":cosines,"sin":sines]
            if index < 8 {
                if convolution[index] == nil {
                    convolution[index] = try Self.zeros([3,8192,3])
                    recurrence[index] = try Self.zeros([3,32,128,128])
                }
                args["active"] = active
                args["conv_state"] = convolution[index]
                args["rec_state"] = recurrence[index]
            }
            let output: MLFeatureProvider
            if index > 0 {
                guard let state, let kv = rows[index-1], kv.count >= hidden.count else { throw NeuralError.format }
                let row = kv[kv.count-hidden.count+batch]
                guard row.start == position && row.count == count else { throw NeuralError.format }
                insert(row.k, row.v, in: state, count: count)
                args["mask"] = mask
                output = try await model.prediction(from: MLDictionaryFeatureProvider(dictionary: args), using: state)
            } else {
                output = try await model.prediction(from: MLDictionaryFeatureProvider(dictionary: args))
            }
            hidden[batch] = try feature(output, "h_out", 8*2560)
            if index < 8 {
                let keys = try feature(output, "k_new", 4*8*256)
                let values = try feature(output, "v_new", 4*8*256)
                rows[index, default: []].append(Rows(start: position, count: count, k: keys, v: values))
                recurrence[index] = try feature(output, "rec_out", 3*32*128*128)
                let past = try feature(output,"conv_out", 3*8192*11)
                let target = Self.ptr(convolution[index]!)
                withExtendedLifetime(past) {
                    let source = Self.ptr(past)
                    for j in 0..<(3*8192) {
                        for k in 0..<3 { target[j*3+k] = source[j*11+count+k] }
                    }
                }
            }
            report.times["part\(index)", default: 0] += Self.time() - start
        }
        position = offset
    }

    private func project(_ model: MLModel, hidden: MLMultiArray, index: Int) async throws -> Int {
        let row = try Self.zeros([1,1,2560])
        Self.ptr(row).update(from: Self.ptr(hidden)+index*2560, count: 2560)
        let start = Self.time()
        let output = try await model.prediction(from: MLDictionaryFeatureProvider(dictionary:["h":row]))
        let result = try feature(output,"logits",248320)
        let ptr = Self.ptr(result)
        var top = 0
        for i in 0..<result.count {
            guard ptr[i].isFinite else { throw NeuralError.nonfinite }
            if ptr[i] > ptr[top] { top = i }
        }
        report.times["head", default: 0] += Self.time() - start
        return top
    }

    private func run(_ tokens: ArraySlice<Int>, last: Int, label: String) async throws -> [Int] {
        guard last > 0, last <= tokens.count, position + tokens.count <= 128 else { throw NeuralError.format }
        var hidden = [MLMultiArray]()
        for i in stride(from: tokens.startIndex, to: tokens.endIndex, by: 8) {
            hidden.append(try inputs(tokens[i..<min(i+8,tokens.endIndex)]))
        }
        for i in 0...8 {
            if Task.isCancelled { throw NeuralError.interrupted }
            if resident[i] == nil { try checkpoint("\(label) · \(i+1) de 10") }
            try await layer(i, hidden: &hidden, length: tokens.count)
        }
        position += tokens.count
        if resident[9] == nil { try checkpoint("\(label) · 10 de 10") }
        let head = try await load(9)
        var predictions = [Int]()
        for i in (tokens.count-last)..<tokens.count {
            if Task.isCancelled { throw NeuralError.interrupted }
            predictions.append(try await project(head, hidden: hidden[i/8], index: i%8))
        }
        return predictions
    }

    private func export(_ ids: ArraySlice<Int>, top: Int) throws -> Data {
        guard position == ids.count, ids.count == 79 else { throw NeuralError.format }
        var data = Data("X7Q35F16".utf8)
        data.reserveCapacity(30000000)
        for id in [ids.count,top]+Array(ids) {
            var value = Int32(id).littleEndian
            withUnsafeBytes(of: &value) { data.append(contentsOf: $0) }
        }
        let history = 8192*3
        let matrix = 32*128*128
        let block = 128*128
        var tmp = [Float16](repeating: 0, count: matrix)
        for i in 0..<8 {
            guard let conv = convolution[i], let rec = recurrence[i], let kv = rows[i] else {
                throw NeuralError.format
            }
            let c = Self.ptr(conv), r = Self.ptr(rec)
            // MLX groups two value heads per key. GGUF stores all first heads, then all second heads.
            func mlxHead(_ h: Int) -> Int { (h % 16) * 2 + h / 16 }
            for layer in 0..<3 {
                for j in 0..<8192 {
                    let channel = j < 4096 ? j : 4096 + mlxHead((j-4096)/128)*128 + j%128
                    for k in 0..<3 { tmp[k*8192+j] = c[layer*history+channel*3+k] }
                }
                tmp.withUnsafeBytes { data.append(contentsOf: $0.prefix(history*2)) }
                for h in 0..<32 {
                    let base = h*block
                    for j in 0..<128 {
                        for k in 0..<128 { tmp[base+j*128+k] = r[layer*matrix+mlxHead(h)*block+k*128+j] }
                    }
                }
                tmp.withUnsafeBytes { data.append(contentsOf: $0) }
            }
            for key in [true,false] {
                for row in kv {
                    let p = Self.ptr(key ? row.k : row.v)
                    for token in 0..<row.count {
                        for head in 0..<4 {
                            let ptr = (p+(head*8+token)*256)
                            data.append(UnsafeRawPointer(ptr).assumingMemoryBound(to: UInt8.self), count: 512)
                        }
                    }
                }
            }
        }
        guard data.count == 28934476 else { throw NeuralError.format }
        return data
    }

    func benchmark(manifest: URL, handoff: ((Data) -> HandoffReport?)? = nil) async throws -> NeuralReport {
        do {
            if let old = try? JSONDecoder().decode(NeuralReport.self, from: Data(contentsOf: record)),
               old.version == report.version, old.strategy == report.strategy, old.stages.count == (keepWeights ? 18 : 10) {
                report.stages = old.stages
            }
            try checkpoint("Verificando Core ML")
            try verifyFiles(manifest)
            let check = Self.copy
            let start = Self.time()
            var next = try await run(check.dropLast(3), last: 1, label: "Leyendo el ejemplo")[0]
            report.firstMs = [Self.time()-start]
            var generated = [next]
            for i in 1...2 {
                let t = Self.time()
                next = try await run([next][...],last: 1,label: "Generando · \(i) de 2")[0]
                report.decodeMs.append(Self.time()-t)
                generated.append(next)
            }
            let target = Array(check.suffix(3))
            report.freeCorrect = zip(generated,target).filter { $0 == $1 }.count
            report.verified = generated == target
            reset()
            let ids = Self.series
            if keepWeights {
                report.seriesDecodeMs = []
                report.seriesPrefixMs = []
                report.seriesHits = 0
                let prefix = ids.count - 17
                for pass in 1...2 {
                    reset()
                    try checkpoint("Comparando con Metal · \(pass) de 2")
                    var t = Self.time()
                    let first = try await run(ids.prefix(prefix), last: 1, label: "Serie")[0]
                    report.seriesPrefixMs?.append(Self.time()-t)
                    if first == ids[prefix] { report.seriesHits? += 1 }
                    for i in prefix..<(ids.count-1) {
                        t = Self.time()
                        let next = try await run(ids[i...i], last: 1, label: "Serie")[0]
                        report.seriesDecodeMs?.append(Self.time()-t)
                        if next == ids[i+1] { report.seriesHits? += 1 }
                    }
                }
                reset()
            }
            let validation = Self.time()
            let top = try await run(ids.dropLast(), last: 17, label: "Validando la serie")
            report.validationMs = Self.time()-validation
            report.evaluated = top.count
            report.correct = zip(top,ids.suffix(17)).filter { $0 == $1 }.count
            if let handoff {
                reset()
                let test = Self.retrieval.dropLast(6)
                let start = Self.time()
                let next = try await run(test, last: 1, label: "Leyendo los tres envíos")[0]
                report.promptMs = Self.time()-start
                report.promptCorrect = next == Self.retrieval[test.count]
                if report.promptCorrect == true {
                    let t = Self.time()
                    let data = try export(test, top: next)
                    report.exportMs = Self.time()-t
                    reset()
                    resident.removeAll()
                    try checkpoint("Comprobando el traspaso a Metal")
                    report.handoff = handoff(data)
                }
            }
            report.complete = true
            try checkpoint("Prueba finalizada")
            return report
        } catch {
            let reason = error as NSError
            report.failedStep = report.status
            if reason.domain == "com.apple.CoreML" {
                report.failure = String(reason.localizedDescription.replacingOccurrences(
                    of: #"(/|file:)\S+"#, with: "(archivo)", options: .regularExpression).prefix(250))
            }
            try? checkpoint("Prueba incompleta · \(reason.domain) \(reason.code)")
            throw error
        }
    }
}
