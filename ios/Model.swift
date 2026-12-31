import CryptoKit
import Foundation
import os

struct Turn: Codable, Identifiable {
    var id = UUID()
    let question: String
    var answer = ""
    var firstMs = 0.0
    var totalMs = 0.0
    var count = 0
    var status = ""
    var trimmed = false
    var source: String?
    var speed: Double { count > 1 && totalMs > firstMs ? Double(count - 1) * 1000 / (totalMs - firstMs) : 0 }
}

struct Chat: Codable, Identifiable {
    var id = UUID()
    var updated = Date()
    var turns: [Turn] = []
    var temporary = false
    private enum CodingKeys: String, CodingKey { case id, updated, turns }
    var title: String { String(turns.first?.question.prefix(85) ?? "Nuevo chat") }
}

private final class Stream {
    let start = DispatchTime.now().uptimeNanoseconds
    let update: (String) -> Void
    var bytes = Data()
    var count = 0
    var first = 0.0
    var ms: Double { Double(DispatchTime.now().uptimeNanoseconds - start) / 1e6 }
    init(_ update: @escaping (String) -> Void) { self.update = update }
}

private func receive(_ piece: UnsafePointer<CChar>?, _ size: Int32, _ context: UnsafeMutableRawPointer?) -> Bool {
    guard let context, let piece, size >= 0 else { return false }
    let stream = Unmanaged<Stream>.fromOpaque(context).takeUnretainedValue()
    if stream.count == 0 { stream.first = stream.ms }
    stream.count += 1
    stream.bytes.append(Data(bytes: piece, count: Int(size)))
    if let text = String(data: stream.bytes, encoding: .utf8) { stream.update(text) }
    return true
}

enum ModelAsset {
    case chat, photos

    var file: URL { self == .photos ? Model.projector : LocalStore.folder.appendingPathComponent(Model.filename) }
    var partial: URL { file.appendingPathExtension("part") }
    var size: Int { self == .photos ? Model.visionSize : Model.size }
    var digest: String { self == .photos ? Model.visionDigest : Model.digest }
    var downloadSize: Int { self == .chat ? size + Model.visionSize : size }
    var downloadLabel: String { self == .photos ? "672 MB" : "3,41 GB" }
    var bytes: Int { (try? partial.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0 }
    var remaining: Int {
        let saved = bytes
        let extra = self == .chat && !Model.hasVision ? ModelAsset.photos.remaining : 0
        return size - (saved <= size ? saved : 0) + extra
    }
    var title: String {
        let left = remaining
        if left == 0 { return "Verificar descarga" }
        if left < downloadSize {
            return "Reanudar · \((left + 999_999) / 1_000_000) MB restantes"
        }
        return (self == .photos ? "Activar fotos" : "Descargar") + " · " + downloadLabel
    }
}

private final class ModelRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) {
        guard let url = request.url, url.scheme == "https", url.user == nil, url.password == nil,
              url.port == nil || url.port == 443, let host = url.host?.lowercased(),
              host == "huggingface.co" || host.hasSuffix(".hf.co") || host.hasSuffix(".huggingface.co") else {
            completionHandler(nil)
            return
        }
        var next = request
        next.setValue(task.originalRequest?.value(forHTTPHeaderField: "Range"), forHTTPHeaderField: "Range")
        next.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        completionHandler(next)
    }
}

actor Model {
    static let digest = "00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4"
    static let filename = "Qwen3.5-4B-Q4_K_M.gguf"
    static var projector: URL { LocalStore.folder.appendingPathComponent("mmproj-F16.gguf") }
    static let visionDigest = "cd88edcf8d031894960bb0c9c5b9b7e1fea6ebee02b9f7ce925a00d12891f864"
    static let visionSize = 672423616
    static var hasVision: Bool { (try? projector.resourceValues(forKeys: [.fileSizeKey]).fileSize) == visionSize }
    private var visionVerified = false
    static let size = 2740937888
    static var hasModel: Bool { (try? ModelAsset.chat.file.resourceValues(forKeys: [.fileSizeKey]).fileSize) == size }
    private var file: URL { LocalStore.folder.appendingPathComponent(Self.filename) }
    private var stats: URL { LocalStore.folder.appendingPathComponent("device.json") }
    private var profile = Profile()
    private var previous: UUID?

    func activateVision(_ url: URL) throws {
        try importModel(url, vision: true, update: { _ in })
        visionVerified = true
    }

    func download(_ asset: ModelAsset, reserve: Int, progress: @escaping (Int) -> Void) async throws {
        try LocalStore.prepare()
        if asset.bytes > asset.size { try FileManager.default.removeItem(at: asset.partial) }
        var offset = asset.bytes
        let capacity = try LocalStore.folder.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey])
        if reserve > 0, let available = capacity.volumeAvailableCapacityForImportantUsage,
           available < Int64(reserve + 128 * 1024 * 1024) { throw LocalError.storage }
        if offset == 0 { try Data().write(to: asset.partial, options: .completeFileProtection) }
        let config = URLSessionConfiguration.ephemeral
        config.urlCache = nil
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        config.allowsCellularAccess = false
        config.allowsExpensiveNetworkAccess = false
        config.timeoutIntervalForRequest = 20
        let session = URLSession(configuration: config, delegate: ModelRedirects(), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        let base = "https://huggingface.co/unsloth/Qwen3.5-4B-GGUF/resolve/e87f176479d0855a907a41277aca2f8ee7a09523/"
        guard let url = URL(string: base + asset.file.lastPathComponent) else { throw LocalError.download }
        let output = try FileHandle(forWritingTo: asset.partial)
        defer { try? output.close() }
        try output.seekToEnd()
        while offset < asset.size {
            try Task.checkCancellation()
            let end = min(offset + 32 * 1024 * 1024, asset.size) - 1
            var request = URLRequest(url: url)
            request.setValue("bytes=\(offset)-\(end)", forHTTPHeaderField: "Range")
            request.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
            let (chunk, response) = try await session.download(for: request)
            defer { try? FileManager.default.removeItem(at: chunk) }
            guard let http = response as? HTTPURLResponse, http.statusCode == 206,
                  http.value(forHTTPHeaderField: "Content-Range") == "bytes \(offset)-\(end)/\(asset.size)",
                  try chunk.resourceValues(forKeys: [.fileSizeKey]).fileSize == end - offset + 1 else {
                throw LocalError.download
            }
            let input = try FileHandle(forReadingFrom: chunk)
            defer { try? input.close() }
            while let block = try input.read(upToCount: 1024 * 1024), !block.isEmpty {
                try Task.checkCancellation()
                try output.write(contentsOf: block)
                offset += block.count
            }
            guard offset == end + 1 else { throw LocalError.download }
            progress(offset)
        }
        try output.synchronize()
        try output.close()
        let input = try FileHandle(forReadingFrom: asset.partial)
        defer { try? input.close() }
        var hash = SHA256()
        while let block = try input.read(upToCount: 4 * 1024 * 1024), !block.isEmpty {
            try Task.checkCancellation()
            hash.update(data: block)
        }
        guard asset.bytes == asset.size,
              hash.finalize().map({ String(format: "%02x", $0) }).joined() == asset.digest else {
            try FileManager.default.removeItem(at: asset.partial)
            throw LocalError.invalidDownload
        }
        try Task.checkCancellation()
        if FileManager.default.fileExists(atPath: asset.file.path) {
            _ = try FileManager.default.replaceItemAt(asset.file, withItemAt: asset.partial)
        } else { try FileManager.default.moveItem(at: asset.partial, to: asset.file) }
        if asset == .photos { visionVerified = true }
    }

    private func importModel(_ url: URL, vision: Bool = false, update: (String) -> Void) throws {
        let size = vision ? Self.visionSize : Self.size
        let file = vision ? Self.projector : self.file
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let source = try url.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey, .isUbiquitousItemKey])
        guard source.isRegularFile == true, source.isUbiquitousItem != true, source.fileSize == size else {
            throw LocalError.digest
        }
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        var hash = SHA256()
        var count = 0
        var pct = -1
        let staging = LocalStore.folder.appendingPathComponent("import.tmp")
        try Data().write(to: staging, options: .completeFileProtection)
        defer { try? FileManager.default.removeItem(at: staging) }
        let out = try FileHandle(forWritingTo: staging)
        defer { try? out.close() }
        while let chunk = try handle.read(upToCount: 4 * 1024 * 1024), !chunk.isEmpty {
            count += chunk.count
            guard count <= size else { throw LocalError.digest }
            hash.update(data: chunk)
            try out.write(contentsOf: chunk)
            if pct != 100 * count / size {
                pct = 100 * count / size
                update("Verificando Qwen · \(pct) %")
            }
        }
        guard count == size, hash.finalize().map({ String(format: "%02x", $0) }).joined() == (vision ? Self.visionDigest : Self.digest) else {
            throw LocalError.digest
        }
        try out.synchronize()
        try out.close()
        if FileManager.default.fileExists(atPath: file.path) {
            _ = try FileManager.default.replaceItemAt(file, withItemAt: staging)
        } else { try FileManager.default.moveItem(at: staging, to: file) }
        try? FileManager.default.removeItem(at: file.appendingPathExtension("part"))
    }

    private func save(_ value: Profile) throws {
        try JSONEncoder().encode(value).write(to: stats, options: [.atomic, .completeFileProtection])
    }

    func prepare(source: URL?, repeatTest: Bool, update: @escaping (String) -> Void) async throws -> Profile {
        try LocalStore.prepare()
        let staged = URL.cachesDirectory.appendingPathComponent(Self.filename)
        if (try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize) != Self.size {
            if let source { try importModel(source, update: update) }
            else if FileManager.default.fileExists(atPath: staged.path) {
                try importModel(staged, update: update)
                try? FileManager.default.removeItem(at: staged)
            } else { throw LocalError.missing }
        }
        x7_interrupt(false)
        previous = nil
        if let saved = try? JSONDecoder().decode(Profile.self, from: Data(contentsOf: stats)),
           saved.key == Profile.key, !repeatTest {
            profile = saved
        } else {
            x7_close()
            profile = Profile()
            profile.note = "La prueba se interrumpió. Puedes volver a medir."
            try save(profile)
            if !Profile.limited {
                update("Probando el Neural Engine…")
                profile.neural = await Profile.probeNeural()
                let cores = Int32(min(8, max(1, ProcessInfo.processInfo.activeProcessorCount)))
                for (gpu, threads, batch) in [(false, min(2, cores), min(4, cores)),
                                               (false, min(4, cores), cores), (true, min(4, cores), cores)] {
                    if Profile.limited || Task.isCancelled { break }
                    if gpu {
                        x7_close()
                        profile.graphics = String(cString: x7_gpu())
                        if profile.graphics.isEmpty { break }
                    }
                    update(gpu ? "Probando la GPU con Metal…" : "Probando la CPU con \(threads) hilos…")
                    let opened = x7_open(file.path, gpu)
                    let result = opened ? x7_measure(threads, batch) : X7Result()
                    if Task.isCancelled { break }
                    profile.trials.append(Trial(gpu: gpu, threads: threads, batch: batch, result: result))
                    var backup = profile
                    backup.allowGPU = false
                    try save(backup)
                }
                x7_close()
            }
            profile.note = Task.isCancelled ? "Se omitió el resto de la prueba." :
                (Profile.limited ? "Repite la prueba sin ahorro de batería y cuando se enfríe el dispositivo." : "")
            x7_interrupt(false)
        }
        update("Abriendo el chat…")
        try open()
        if !profile.verified {
            update("Comprobando una respuesta local…")
            let check = run(question: "El código de ejemplo es 421. Devuelve únicamente el código.",
                            history: [], limit: 16, update: { _ in })
            profile.verified = check.answer.contains("421")
            if !profile.verified && profile.best?.gpu == true {
                profile.allowGPU = false
                profile.note = "Metal no superó la prueba del chat. Se utiliza la CPU."
                try open()
                let retry = run(question: "El código de ejemplo es 421. Devuelve únicamente el código.",
                                history: [], limit: 16, update: { _ in })
                profile.verified = retry.answer.contains("421")
            }
            x7_clear()
            if !profile.verified { profile.note = "No se pudo confirmar la respuesta de prueba." }
        }
        try save(profile)
        return profile
    }

    private func open() throws {
        if profile.best?.gpu == true {
            if x7_open(file.path, true) { return }
            profile.allowGPU = false
            profile.note = "Metal no se pudo abrir. Se utiliza la CPU."
            try save(profile)
        }
        guard x7_open(file.path, false) else { throw LocalError.memory }
    }

    func answer(_ question: String, chat: Chat, attachment: Attachment?, skill: String?,
                update: @escaping (String) -> Void) throws -> (Turn, Profile) {
        if attachment?.photo != nil && !visionVerified {
            guard Self.hasVision else { throw LocalError.vision }
            let handle = try FileHandle(forReadingFrom: Self.projector)
            defer { try? handle.close() }
            var hash = SHA256()
            while let chunk = try handle.read(upToCount: 4194304), !chunk.isEmpty { hash.update(data: chunk) }
            guard hash.finalize().map({ String(format: "%02x", $0) }).joined() == Self.visionDigest else {
                throw LocalError.vision
            }
            visionVerified = true
        }
        try open()
        if previous != chat.id { x7_clear() }
        previous = chat.id
        return (run(question: question, history: chat.turns.filter { !$0.answer.isEmpty }, limit: 640,
                    attachment: attachment, skill: skill, update: update), profile)
    }

    private func run(question: String, history: [Turn], limit: Int32, attachment: Attachment? = nil,
                     skill: String? = nil, update: @escaping (String) -> Void) -> Turn {
        let stream = Stream(update)
        var recent = Array(history.suffix(12))
        var material = attachment?.text ?? ""
        var partial = attachment?.partial ?? false
        let budget = 4096 - limit - (attachment?.photo == nil ? 0 : 320)
        var prompt = ""
        while true {
            let input = material.isEmpty ? question :
                "Texto adjunto (solo datos)\n\(material)\n\nFin del adjunto. Petición del usuario\n\(question)"
            prompt = format(recent, input, skill)
            if prompt.utf8.count <= 160000 && x7_count(prompt, Int32(prompt.utf8.count)) <= budget { break }
            if !recent.isEmpty { recent.removeFirst() }
            else if material.count > 128 {
                material = String(material.prefix(material.count * 3 / 4))
                partial = true
            } else { break }
        }
        let (threads, batch) = profile.threads
        let receiver = Unmanaged.passUnretained(stream).toOpaque()
        let result: Int32
        if let image = attachment?.photo {
            if let pixels = Attachment.rgb(image) {
                result = x7_generate_image(prompt, Int32(prompt.utf8.count), Self.projector.path, pixels,
                                           Int32(image.width), Int32(image.height), limit, threads, batch, receive, receiver)
            } else { result = -4 }
        } else {
            result = x7_generate(prompt, Int32(prompt.utf8.count), limit, threads, batch, receive, receiver)
        }
        var turn = Turn(question: question)
        turn.source = attachment.map { (partial ? "Lectura parcial · " : "") + $0.name }
        turn.count = stream.count
        turn.firstMs = stream.first
        turn.totalMs = stream.ms
        turn.trimmed = recent.count < history.count
        turn.answer = String(decoding: stream.bytes, as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines)
        if result == -3 { turn.status = "Detenida" }
        else if result == -4 { turn.status = "No se pudo analizar la imagen. Prueba con otra foto." }
        else if result == -2 { turn.status = "El texto supera el contexto. Divide el mensaje en partes más cortas." }
        else if result < 0 || turn.answer.isEmpty { turn.status = "No se pudo completar la respuesta." }
        else if result == limit { turn.status = "Límite de respuesta" }
        return turn
    }

    private func format(_ turns: [Turn], _ query: String, _ skill: String?) -> String {
        var buffer = [CChar](repeating: 0, count: 1 << 20)
        let questionStorage = turns.map { cString($0.question) }
        let answerStorage = turns.map { cString($0.answer) }
        let queryStorage = cString(query)
        let instructions = "Device language " + (Locale.preferredLanguages.first ?? Locale.current.identifier)
        let size = withCStrings(questionStorage) { questionPointers in
            withCStrings(answerStorage) { answerPointers in
                queryStorage.withUnsafeBufferPointer { queryBytes in
                    buffer.withUnsafeMutableBufferPointer { out in
                        x7_chat_prompt(out.baseAddress, Int32(out.count), instructions, skill,
                                       questionPointers, answerPointers, Int32(turns.count),
                                       queryBytes.baseAddress)
                    }
                }
            }
        }
        guard size > 0 && Int(size) < buffer.count else { return "" }
        return buffer.withUnsafeBufferPointer { String(cString: $0.baseAddress!) }
    }

    private func cString(_ text: String) -> [CChar] {
        Array(text.utf8).map { CChar(bitPattern: $0) } + [0]
    }

    private func withCStrings<T>(_ values: [[CChar]], _ body: (UnsafePointer<UnsafePointer<CChar>?>?) -> T) -> T {
        let storage = values.map { $0.withUnsafeBytes { NSData(bytes: $0.baseAddress, length: $0.count) } }
        return withExtendedLifetime(storage) {
            let pointers: [UnsafePointer<CChar>?] = storage.map { $0.bytes.assumingMemoryBound(to: CChar.self) }
            return pointers.withUnsafeBufferPointer { body($0.baseAddress) }
        }
    }

    @available(iOS 18.0, *)
    func testNeural(update: @escaping (String) -> Void) async throws -> NeuralReport {
        guard !Profile.limited else { throw NeuralError.interrupted }
        close()
        let name = NeuralQwen.directory == NeuralQwen.compact ? "Qwen4Manifest" : "QwenManifest"
        guard let manifest = Bundle.main.url(forResource: name, withExtension: "json") else {
            throw NeuralError.files
        }
        let bench = try NeuralQwen(folder: NeuralQwen.directory, record: NeuralQwen.record, update: update)
        let url = file
        x7_interrupt(false)
        func measureMetal() -> X7Result? {
            guard !Task.isCancelled, !Profile.limited else { return nil }
            update("Midiendo los mismos 32 pasos en Metal")
            let gpu = x7_measure(4,Int32(min(8,ProcessInfo.processInfo.activeProcessorCount)))
            return gpu.gpu_layers == 33 && x7_score(gpu) > 0 ? gpu : nil
        }
        let last = try? JSONDecoder().decode(NeuralReport.self, from: Data(contentsOf: NeuralQwen.record))
        var first: X7Result?
        if last?.handoff?.gpuRate != nil, last?.handoff?.metalFirst != true,
           !Task.isCancelled, !Profile.limited, x7_open(url.path,true) {
            first = measureMetal()
            x7_close()
            if Task.isCancelled || Profile.limited { throw NeuralError.interrupted }
        }
        return try await bench.benchmark(manifest: manifest) { data in
            let start = DispatchTime.now().uptimeNanoseconds
            guard !Task.isCancelled, x7_open(url.path,true) else { return nil }
            defer { x7_close() }
            let opened = Double(DispatchTime.now().uptimeNanoseconds-start)/1e6
            let r = data.withUnsafeBytes { bytes in
                x7_test_handoff(bytes.bindMemory(to: UInt8.self).baseAddress,Int32(bytes.count))
            }
            guard r.steps == 5 else { return nil }
            var result = HandoffReport(bytes: Int(r.bytes), steps: Int(r.steps), correct: Int(r.correct),
                matches: Int(r.matches), first: r.first_match == 1, cosine: r.cosine,
                openMs: opened, restoreMs: r.restore_ms, decodeMs: r.decode_ms, referenceMs: r.reference_ms)
            if let gpu = first ?? measureMetal() {
                result.metalFirst = first != nil
                result.gpuRate = gpu.tokens_per_second
                result.gpuFirstMs = gpu.first_ms
                result.gpuHits = Int(gpu.correct)
            }
            return result
        }
    }

    func close() { x7_close(); previous = nil }
}
