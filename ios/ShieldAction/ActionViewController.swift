import UIKit
import SwiftUI
import UniformTypeIdentifiers

final class ActionViewController: UIViewController {
    private var screen: UIHostingController<ActionReport>?

    override func viewDidLoad() {
        super.viewDidLoad()
        let screen = UIHostingController(rootView: ActionReport(close: { [weak self] in
            self?.extensionContext?.completeRequest(returningItems: nil)
        }))
        self.screen = screen
        addChild(screen)
        screen.view.frame = view.bounds
        screen.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(screen.view)
        screen.didMove(toParent: self)
        guard let input = extensionContext?.inputItems.first as? NSExtensionItem,
              let source = input.attachments?.first else { finish(nil); return }
        if let type = [UTType.audio, .pdf, .image].first(where: { source.hasItemConformingToTypeIdentifier($0.identifier) }) {
            let actual = source.registeredTypeIdentifiers.first { UTType($0)?.conforms(to: type) == true } ?? type.identifier
            screen.rootView.audio = type == .audio
            source.loadFileRepresentation(forTypeIdentifier: actual) { [weak self] url, _ in
                let file = url.flatMap { value in
                    try? (type == .audio ? VoiceNote.read(value) : Attachment.read(value, photo: type == .image))
                }
                Task { @MainActor in self?.finish(file) }
            }
        } else {
            let isLink = source.hasItemConformingToTypeIdentifier(UTType.url.identifier)
            source.loadItem(forTypeIdentifier: isLink ? UTType.url.identifier : UTType.plainText.identifier) { [weak self] data, _ in
                var text: String?
                if let url = data as? URL {
                    if ["https", "http"].contains(url.scheme?.lowercased()) { text = url.absoluteString }
                } else if let value = data as? String { text = value }
                else if let bytes = data as? Data, bytes.count <= 16 * 1024 * 1024 { text = String(data: bytes, encoding: .utf8) }
                let file = text.flatMap { try? Attachment.document("Texto", $0) }
                Task { @MainActor in self?.finish(file, isLink: isLink) }
            }
        }
    }

    private func finish(_ file: Attachment?, isLink: Bool = false) {
        Task {
            let result = await Task.detached { () -> ShieldResult? in
                guard let file, let rules = ShieldRules.shared else { return nil }
                return try? rules.inspect(file, linkOnly: isLink)
            }.value
            screen?.rootView.extracted = file?.transcript == true ? file?.text ?? "" : result?.recognized ?? ""
            screen?.rootView.result = result
            screen?.rootView.partial = file?.partial == true
            screen?.rootView.loading = false
        }
    }
}

private struct ActionReport: View {
    let close: () -> Void
    var loading = true
    var result: ShieldResult?
    var partial = false
    var audio = false
    var extracted = ""

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    if loading { ProgressView(audio ? "Transcribiendo con Whisper en el dispositivo…" : "Analizando en el dispositivo…") }
                    else if let result {
                        if partial || result.partial { Text(audio ? "Transcripción parcial · hasta 2 minutos" : "Lectura parcial").foregroundStyle(.orange) }
                        if result.qrCount > 0 { Text("Códigos QR leídos · \(result.qrCount)") }
                        Text(result.title).font(.title2.bold()).foregroundStyle(result.high ? Color.red : Color.primary)
                        if !result.domains.isEmpty {
                            Text("Dominios visibles").foregroundStyle(.secondary)
                            Text(verbatim: result.domains.joined(separator: "\n")).font(.system(.body, design: .monospaced))
                        }
                        ForEach(result.reasons, id: \.self) { reason in Label(reason, systemImage: "exclamationmark.circle") }
                        Text(result.advice).fontWeight(.semibold)
                        if !extracted.isEmpty {
                            Text(audio ? "Whisper · Nota de voz" : "Texto de la imagen").font(.headline)
                            Text(verbatim: extracted).font(.callout)
                            Text("Puede haber errores. Comprueba el texto antes de actuar.").font(.footnote).foregroundStyle(.secondary)
                        }
                        Text("Análisis local sin historial. X7 no ha abierto los enlaces ni comprobado su reputación.").font(.footnote).foregroundStyle(.secondary)
                    } else { Text(audio ? LocalError.voiceNote.rawValue : "No se pudo analizar. Comparte un único mensaje, enlace, imagen o PDF de hasta 16 MB.") }
                }.frame(maxWidth: 580, alignment: .leading).padding(20)
            }
            .navigationTitle("X7 Shield").navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Cerrar", action: close) }
        }
    }
}
