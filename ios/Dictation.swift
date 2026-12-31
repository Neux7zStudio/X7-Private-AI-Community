import AVFoundation
import SwiftUI

@MainActor
final class Dictation: ObservableObject {
    @Published private(set) var busy = false
    @Published private(set) var recording = false
    @Published private(set) var seconds = 0
    @Published var warning = ""
    private var engine: AVAudioEngine?
    private var input: VoiceBuffer?
    private var timer: Task<Void, Never>?
    private var sessionID = UUID()

    func start(_ session: ChatSession) {
        guard !busy, session.ready, !session.replying, !session.reading else { return }
        busy = true
        warning = ""
        let id = UUID()
        sessionID = id
        Task {
            let allowed = await AVAudioApplication.requestRecordPermission()
            guard id == sessionID else { return }
            guard allowed else {
                busy = false
                warning = "Para dictar, permite el micrófono en los ajustes de X7."
                return
            }
            if UIApplication.shared.applicationState != .active { try? await Task.sleep(for: .milliseconds(300)) }
            guard sessionID == id, UIApplication.shared.applicationState == .active else { cancel(); return }
            do {
                let audio = AVAudioSession.sharedInstance()
                try audio.setCategory(.record, mode: .measurement)
                try audio.setActive(true)
                let engine = AVAudioEngine()
                let node = engine.inputNode
                let format = node.outputFormat(forBus: 0)
                guard let sink = VoiceBuffer(from: format) else { throw LocalError.inference }
                self.engine = engine
                input = sink
                node.installTap(onBus: 0, bufferSize: 2048, format: format) { buffer, _ in sink.append(buffer) }
                try engine.start()
                seconds = 0
                recording = true
                timer = Task {
                    for elapsed in 1...30 {
                        try? await Task.sleep(for: .seconds(1))
                        guard !Task.isCancelled, self.recording, self.sessionID == id else { return }
                        self.seconds = elapsed
                    }
                    finish(session)
                }
            } catch {
                cancel()
                warning = "No se pudo iniciar el micrófono."
            }
        }
    }

    private func stopAudio() {
        timer?.cancel()
        timer = nil
        engine?.stop()
        engine?.inputNode.removeTap(onBus: 0)
        engine = nil
        recording = false
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    func cancel() {
        guard busy else { return }
        sessionID = UUID()
        stopAudio()
        input = nil
        busy = false
    }

    func finish(_ session: ChatSession) {
        guard recording else { return }
        let id = sessionID
        stopAudio()
        let audio = input?.take() ?? []
        input = nil
        let lang = Locale.preferredLanguages.first.flatMap { Locale(identifier: $0).language.languageCode?.identifier } ?? ""
        Task {
            let text: String? = await Task.detached(priority: .userInitiated) {
                return try? VoiceNote.recognize(audio, language: lang)
            }.value
            guard id == sessionID else { return }
            busy = false
            guard let text else { warning = "No se pudo transcribir el dictado local."; return }
            guard !text.isEmpty else { warning = "No se ha detectado voz. Prueba de nuevo."; return }
            let draft = session.draft + (session.draft.isEmpty ? "" : " ") + text
            guard draft.count <= 8000, draft.utf8.count <= 32000 else {
                warning = "No cabe el dictado. Acorta el mensaje e inténtalo de nuevo."
                return
            }
            session.draft = draft
        }
    }
}
