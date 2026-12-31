import AVFoundation
import UniformTypeIdentifiers

final class VoiceBuffer {
    let converter: AVAudioConverter
    let format: AVAudioFormat
    private var samples = [Int16]()
    private let lock = NSLock()

    private let capacity: Int
    init?(from input: AVAudioFormat, capacity: Int = 480000) {
        self.capacity = capacity
        guard input.sampleRate > 0, input.channelCount > 0,
              let format = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: 16000,
                                         channels: 1, interleaved: false),
              let converter = AVAudioConverter(from: input, to: format) else { return nil }
        self.converter = converter
        self.format = format
        samples.reserveCapacity(capacity)
    }

    @discardableResult
    func append(_ buffer: AVAudioPCMBuffer) -> Bool {
        let n = AVAudioFrameCount(ceil(Double(buffer.frameLength) * 16000 / buffer.format.sampleRate)) + 128
        guard let output = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: n) else { return false }
        var used = false
        var error: NSError?
        let status = converter.convert(to: output, error: &error) { _, flag in
            if used { flag.pointee = .noDataNow; return nil }
            used = true
            flag.pointee = .haveData
            return buffer
        }
        guard status != .error, let pcm = output.int16ChannelData?[0] else { return false }
        lock.lock()
        defer { lock.unlock() }
        samples.append(contentsOf: UnsafeBufferPointer(start: pcm, count: min(capacity - samples.count, Int(output.frameLength))))
        return true
    }

    var full: Bool {
        lock.lock()
        defer { lock.unlock() }
        return samples.count == capacity
    }

    func take() -> [Int16] {
        lock.lock()
        defer { lock.unlock() }
        var value: [Int16] = []
        swap(&value, &samples)
        return value
    }
}

enum VoiceNote {
    static func recognize(_ audio: [Int16], language: String) throws -> String {
        if audio.isEmpty { return "" }
        let bundle = Bundle.main
        let app = bundle.bundleURL.deletingLastPathComponent().deletingLastPathComponent()
        let url = bundle.bundleURL.pathExtension == "appex" ? app.appendingPathComponent("ggml-tiny-q5_1.bin")
            : bundle.url(forResource: "ggml-tiny-q5_1", withExtension: "bin")
        guard let url else { throw LocalError.voiceNote }
        var bytes = [CChar](repeating: 0, count: 8192)
        let n = x7_dictate(url.path, audio, Int32(audio.count), &bytes, 8192, language)
        guard n >= 0 else { throw LocalError.voiceNote }
        return String(cString: bytes).trimmingCharacters(in: .whitespacesAndNewlines)
    }

    static func accepts(_ url: URL) -> Bool {
        let ext = url.pathExtension.lowercased()
        return ["oga", "opus", "ogg", "m4a", "aac", "wav", "mp3", "flac", "amr", "caf", "aiff"].contains(ext)
            || UTType(filenameExtension: ext)?.conforms(to: .audio) == true
    }

    static func read(_ url: URL) throws -> Attachment {
        guard url.isFileURL else { throw LocalError.voiceNote }
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let meta = try url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey, .isUbiquitousItemKey])
        guard meta.isRegularFile == true, meta.isUbiquitousItem != true,
              let size = meta.fileSize, (1...16 * 1024 * 1024).contains(size) else { throw LocalError.voiceNote }
        let file = try AVAudioFile(forReading: url)
        let format = file.processingFormat
        let limit = 120 * 16000
        guard (8000...192000).contains(format.sampleRate), (1...8).contains(format.channelCount),
              let input = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 2048),
              let output = VoiceBuffer(from: format, capacity: limit + 1) else { throw LocalError.voiceNote }
        let length = file.length
        guard length > 0 else { throw LocalError.voiceNote }
        var frames: AVAudioFramePosition = 0
        while frames < length && !output.full {
            try Task.checkCancellation()
            let next = AVAudioFrameCount(min(length - frames, AVAudioFramePosition(input.frameCapacity)))
            try file.read(into: input, frameCount: next)
            if input.frameLength == 0 { break }
            frames += AVAudioFramePosition(input.frameLength)
            guard output.append(input) else { throw LocalError.voiceNote }
            if input.frameLength < next { break }
        }
        var pcm = output.take()
        defer { pcm.withUnsafeMutableBufferPointer { $0.update(repeating: 0) } }
        let lang = Locale.preferredLanguages.first.flatMap { Locale(identifier: $0).language.languageCode?.identifier } ?? ""
        var text = ""
        var partial = pcm.count > limit || frames < length
        for start in stride(from: 0, to: min(limit, pcm.count), by: 480000) {
            try Task.checkCancellation()
            let end = min(start + 480000, pcm.count)
            let part = try recognize(Array(pcm[start..<end]), language: lang)
            if !part.isEmpty { text += part + "\n" }
            else if end - start >= 16000 { partial = true }
        }
        guard !text.isEmpty else { throw LocalError.voiceNote }
        var item = try Attachment.document("Nota de voz", text, partial: partial)
        item.transcript = true
        return item
    }
}
