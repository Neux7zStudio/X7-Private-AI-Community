import SwiftUI
import PhotosUI

struct ChatSkill: Identifiable {
    let id: String
    let name: String
    let prompt: String

    static let builtIn: [ChatSkill] = (0..<x7_skill_count()).compactMap { index in
        var item = X7Skill()
        guard x7_skill(index, &item), let id = item.id, let name = item.name, let prompt = item.prompt else { return nil }
        return ChatSkill(id: String(cString: id), name: String(cString: name), prompt: String(cString: prompt))
    }
}

@MainActor
final class ChatSession: ObservableObject {
    @Published var chats: [Chat] = []
    @Published var current = Chat()
    @Published var profile = Profile()
    @Published var draft = ""
    @Published var skill: ChatSkill?
    @Published var attachment: Attachment?
    @Published var reading = false
    @Published var attachmentError = ""
    @Published var status = "Abriendo el chat…"
    @Published var warning = ""
    @Published var ready = false
    @Published var working = true
    @Published var downloading: ModelAsset?
    @Published var downloadingVision = false
    @Published var downloadPercent = 0
    @Published var replying = false
    @Published var stopping = false
    @Published var measuring = false
    @Published var neural: NeuralReport?
    private var started = false
    private var canSave = false
    private var task: Task<Void, Never>?
    private let model = Model()

    func start() {
        guard !started else { return }
        started = true
        do {
            chats = try LocalStore.load()
            canSave = true
        } catch { warning = "No se pudo leer el historial. No se sobrescribirá." }
        if #available(iOS 18.0, *), NeuralQwen.installed {
            neural = try? JSONDecoder().decode(NeuralReport.self, from: Data(contentsOf: NeuralQwen.record))
            if ProcessInfo.processInfo.arguments.contains("--benchmark-qwen") {
                testNeural()
                return
            }
        }
        prepare()
    }

    @available(iOS 18.0, *)
    func testNeural() {
        guard !replying, task == nil else { return }
        ready = false
        measuring = true
        working = true
        status = "Preparando la prueba de Core ML…"
        UIApplication.shared.isIdleTimerDisabled = true
        task = Task {
            do {
                neural = try await model.testNeural { [weak self] value in
                    DispatchQueue.main.async {
                        guard let self, self.measuring else { return }
                        self.status = value
                    }
                }
            } catch {
                neural = try? JSONDecoder().decode(NeuralReport.self, from: Data(contentsOf: NeuralQwen.record))
                if Profile.limited {
                    var report = neural ?? NeuralReport()
                    report.deferredAt = ISO8601DateFormatter().string(from: Date())
                    report.deferredReason = ProcessInfo.processInfo.isLowPowerModeEnabled
                        ? "Prueba aplazada por ahorro de batería." : "Prueba aplazada por temperatura."
                    try? JSONEncoder().encode(report).write(to: NeuralQwen.record, options: .atomic)
                    neural = report
                }
            }
            measuring = false
            task = nil
            prepare()
        }
    }

    func download(_ asset: ModelAsset) {
        let photos = asset == .photos
        guard !working, !replying, !reading, task == nil, ready == photos else { return }
        downloading = asset
        let total = asset.downloadSize
        let files: [ModelAsset] = !photos && !Model.hasVision ? [.photos, .chat] : [asset]
        downloadPercent = 100 * (total - asset.remaining) / total
        ready = false
        working = true
        status = asset.remaining == 0 ? "Verificando el archivo…" : "Mantén X7 abierto. Si sales, podrás reanudar la descarga."
        UIApplication.shared.isIdleTimerDisabled = true
        task = Task {
            var message = ""
            do {
                for file in files {
                    try Task.checkCancellation()
                    downloadingVision = file == .photos
                    let reserve = asset.remaining
                    let saved = file.bytes
                    let previous = total - reserve - (saved <= file.size ? saved : 0)
                    try await model.download(file, reserve: reserve) { [weak self] offset in
                        DispatchQueue.main.async {
                            guard let self, self.downloading == asset, self.downloadingVision == (file == .photos) else { return }
                            self.downloadPercent = 100 * (previous + offset) / total
                            if self.downloadPercent == 100 { self.status = "Verificando el archivo…" }
                        }
                    }
                }
            } catch {
                message = Task.isCancelled ? "Descarga en pausa. Puedes continuar cuando quieras."
                    : (error as? LocalError)?.rawValue ?? LocalError.download.rawValue
            }
            downloading = nil
            downloadingVision = false
            working = false
            task = nil
            UIApplication.shared.isIdleTimerDisabled = false
            ready = photos
            if photos {
                attachmentError = message.isEmpty ? "Fotos activadas. Ya puedes elegir una foto." : message
            } else if message.isEmpty { prepare() }
            else { status = message }
        }
    }

    func pauseDownload() {
        if downloading != nil { task?.cancel() }
    }

    func discardDownload(_ asset: ModelAsset) {
        guard !working else { return }
        do {
            let files: [ModelAsset] = asset == .chat ? [.photos, .chat] : [.photos]
            for file in files where FileManager.default.fileExists(atPath: file.partial.path) {
                try FileManager.default.removeItem(at: file.partial)
            }
            if asset == .photos { attachmentError = "Descarga parcial eliminada." }
            else { status = LocalError.missing.rawValue }
        } catch { warning = "No se pudo borrar la descarga." }
    }

    func prepare(source: URL? = nil, repeatTest: Bool = false) {
        guard !replying, task == nil else { return }
        ready = false
        working = true
        status = "Preparando Qwen 3.5…"
        UIApplication.shared.isIdleTimerDisabled = true
        task = Task {
            defer {
                working = false
                measuring = false
                task = nil
                UIApplication.shared.isIdleTimerDisabled = false
            }
            do {
                profile = try await model.prepare(source: source, repeatTest: repeatTest) { [weak self] value in
                    DispatchQueue.main.async {
                        guard let self, self.working else { return }
                        self.status = value
                        self.measuring = value.hasPrefix("Probando")
                    }
                }
                ready = true
                status = ""
            } catch let error as LocalError { status = error.rawValue }
            catch { status = "No se pudo abrir el archivo. Revisa el almacenamiento y vuelve a intentarlo." }
        }
    }

    func skip() {
        guard measuring else { return }
        measuring = false
        task?.cancel()
        x7_interrupt(true)
    }

    func select(_ chat: Chat = Chat()) {
        guard !replying, ready else { return }
        draft = ""
        attachment = nil
        attachmentError = ""
        current = chat
        Task { await model.close() }
    }

    func remove(_ chat: Chat) {
        guard !replying else { return }
        if current.id == chat.id { select() }
        chats.removeAll { $0.id == chat.id }
        save()
    }

    private func save() {
        guard canSave else { return }
        do { try LocalStore.save(chats) }
        catch { warning = "No se pudieron guardar los cambios en el dispositivo." }
    }

    private func syncChat() {
        guard !current.temporary else { return }
        current.updated = Date()
        chats.removeAll { $0.id == current.id }
        chats.insert(current, at: 0)
        save()
    }

    func stop() {
        guard replying else { return }
        stopping = true
        x7_interrupt(true)
    }

    func attach(file: URL? = nil, photo: PhotosPickerItem? = nil, vision: Bool = false) {
        guard !reading, !replying, downloading == nil else { return }
        let chat = current.id
        attachmentError = ""
        reading = true
        Task {
            defer { reading = false }
            do {
                let item: Attachment
                if let file {
                    if vision {
                        try await model.activateVision(file)
                        if chat == current.id { attachmentError = "Análisis de fotos activado." }
                        return
                    }
                    item = try await Task.detached(priority: .userInitiated) { try Attachment.read(file) }.value
                } else if let loaded = try await photo?.loadTransferable(type: PhotoInput.self) {
                    item = loaded.item
                } else { throw LocalError.attachment }
                guard chat == current.id else { return }
                if item.photo != nil && !Model.hasVision { throw LocalError.vision }
                attachment = item
            } catch {
                if chat == current.id {
                    attachmentError = vision ? "El complemento de fotos no coincide o falta espacio. Prueba a descargarlo desde Adjuntar." :
                        (error as? LocalError)?.rawValue ?? LocalError.attachment.rawValue
                }
            }
        }
    }

    func send(retry: Bool = false) {
        guard !reading, !retry || current.turns.last?.source == nil else { return }
        let item = retry ? nil : attachment
        var question = (retry ? current.turns.last?.question ?? "" : draft)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        if question.isEmpty, let item { question = item.question }
        guard ready, !replying, !question.isEmpty, question.utf8.count <= 32000, question.count <= 8000 else { return }
        if retry { current.turns.removeLast() } else { draft = ""; attachment = nil; attachmentError = "" }
        let history = current
        let skillPrompt = skill?.prompt
        var turn = Turn(question: question)
        turn.source = item?.name
        turn.status = "Interrumpida"
        let id = turn.id
        current.turns.append(turn)
        syncChat()
        replying = true
        x7_interrupt(false)
        UIApplication.shared.isIdleTimerDisabled = true
        let index = current.turns.count - 1
        Task {
            defer {
                replying = false
                stopping = false
                UIApplication.shared.isIdleTimerDisabled = false
                if current.id == history.id { syncChat() }
            }
            guard current.id == history.id else { return }
            do {
                let (answer, effective) = try await model.answer(question, chat: history, attachment: item, skill: skillPrompt) { [weak self] text in
                    DispatchQueue.main.async {
                        guard let self, self.replying, self.current.turns.last?.id == id else { return }
                        self.current.turns[index].answer = text
                    }
                }
                guard current.id == history.id else { return }
                profile = effective
                current.turns[index] = answer
            } catch {
                guard current.id == history.id else { return }
                current.turns[index].status = (error as? LocalError)?.rawValue ?? "No se pudo abrir el modelo. Libera memoria y vuelve a probar." }
        }
    }

    func shieldReview(_ item: Attachment, instructions: String) async throws -> String {
        guard ready, !working, !replying, !reading else { throw LocalError.inference }
        var input = item
        input.text = String(input.text.prefix(5000)).replacingOccurrences(of: "<|", with: "< |")
        x7_interrupt(false)
        let (turn, _) = try await model.answer("Analiza el posible fraude del adjunto.", chat: Chat(),
                                               attachment: input, skill: instructions, update: { _ in })
        guard !turn.answer.isEmpty, turn.status.isEmpty else { throw LocalError.inference }
        return turn.answer
    }

    func background() {
        pauseDownload()
        if replying { stop() }
        if current.temporary {
            current = Chat(temporary: true)
            draft = ""
            attachment = nil
            attachmentError = ""
        }
        if measuring { skip() }
        if !working { Task { await model.close() } }
    }
}
