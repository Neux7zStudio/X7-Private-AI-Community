import LocalAuthentication
import SwiftUI
import UIKit

@MainActor
final class AppAccess: ObservableObject {
    @Published private(set) var enabled = UserDefaults.standard.bool(forKey: "lockX7")
    @Published private(set) var locked = UserDefaults.standard.bool(forKey: "lockX7")
    @Published private(set) var message = ""
    @Published private(set) var busy = false
    @Published var pendingFile: URL?
    private var context: LAContext?
    private var cover: UIView?

    func authenticate(change: Bool? = nil) {
        guard !busy else { return }
        let request = LAContext()
        request.localizedCancelTitle = "Cancelar"
        guard request.canEvaluatePolicy(.deviceOwnerAuthentication, error: nil) else {
            message = "Configura un código de desbloqueo en los ajustes del dispositivo."
            return
        }
        message = ""
        busy = true
        context = request
        let purpose = change == nil ? "Desbloquear X7" : "Cambiar el bloqueo de X7"
        Task {
            let success = try? await request.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: purpose)
            guard context === request else { return }
            context = nil
            busy = false
            guard success == true else {
                message = "No se confirmó tu identidad. Puedes volver a intentarlo."
                return
            }
            if let change {
                UserDefaults.standard.set(change, forKey: "lockX7")
                enabled = change
            }
            locked = false
        }
    }

    func close() {
        context?.invalidate()
        context = nil
        message = ""
        busy = false
        locked = enabled
    }

    func obscure(_ value: Bool) {
        if !value {
            cover?.removeFromSuperview()
            cover = nil
        } else if cover == nil,
                  let window = UIApplication.shared.connectedScenes.compactMap({ ($0 as? UIWindowScene)?.keyWindow }).first {
            let view = UIView(frame: window.bounds)
            view.backgroundColor = .white
            view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
            view.accessibilityViewIsModal = true
            window.addSubview(view)
            cover = view
        }
    }
}

struct AccessRoot: View {
    @StateObject private var access = AppAccess()
    @StateObject private var session = ChatSession()
    @Environment(\.scenePhase) private var phase
    @State private var viewID = UUID()

    var body: some View {
        Group {
            if access.locked {
                VStack(spacing: 20) {
                    Image(systemName: "lock").font(.largeTitle)
                    Text("X7 está bloqueada").font(.titleFace(23))
                    Button("Desbloquear X7") { access.authenticate() }
                        .buttonStyle(.borderedProminent).tint(Color.copy).foregroundStyle(.white).controlSize(.large).disabled(access.busy)
                    if !access.message.isEmpty { Text(access.message).foregroundStyle(Color.muted) }
                }.padding().multilineTextAlignment(.center)
            } else {
                ChatView(session: session).id(viewID)
            }
        }
        .environmentObject(access)
        .onOpenURL { url in if url.isFileURL { access.pendingFile = url } }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.willResignActiveNotification)) { _ in
            access.obscure(true)
        }
        .onChange(of: phase) { _, value in
            if value == .active { access.obscure(false) }
            if value == .background {
                if session.current.temporary { viewID = UUID() }
                session.background()
                access.close()
            }
        }
    }
}

struct ReviewSheet: View {
    let text: String
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ProtectedTextView(initial: text)
                .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cerrar") { dismiss() } } }
        }
    }
}

struct ProtectedTextView: View {
    @State private var source: String
    @State private var terms = ""
    @State private var masked = ""
    @State private var warning = ""
    @State private var accepted = false
    @State private var copied = false
    @FocusState private var focused: Bool

    init(initial: String) {
        _source = State(initialValue: initial)
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                if masked.isEmpty {
                    Text("Busca correos, teléfonos, DNI, NIE e IBAN españoles en este dispositivo. Solo se revisa el texto.")
                    TextField("Pega o escribe aquí el texto", text: $source, axis: .vertical)
                        .lineLimit(4...10).focused($focused)
                        .padding(12).background(Color.panel, in: RoundedRectangle(cornerRadius: 12))
                        .accessibilityIdentifier("privacySource")
                    Text("Otros datos que quieras ocultar").font(.titleFace(17))
                    Text("Escribe los nombres, direcciones o diagnósticos tal como aparecen. Hasta 64 términos.")
                        .font(.inter(14)).foregroundStyle(Color.muted)
                    TextField("Un término por línea", text: $terms, axis: .vertical)
                        .lineLimit(2...6)
                        .padding(12).background(Color.panel, in: RoundedRectangle(cornerRadius: 12))
                        .accessibilityIdentifier("privacyTerms")
                    if !warning.isEmpty { Text(warning).foregroundStyle(Color.amber) }
                    Button { review() } label: { Text("Revisar texto").frame(maxWidth: .infinity) }
                        .buttonStyle(.borderedProminent).tint(Color.copy).foregroundStyle(.white).controlSize(.large)
                } else {
                    Text("Comprueba los datos que quedan antes de compartir. Ocultar datos no garantiza el anonimato.")
                        .foregroundStyle(Color.muted)
                    Text(verbatim: masked).frame(maxWidth: .infinity, alignment: .leading)
                        .padding(14).background(Color.panel, in: RoundedRectangle(cornerRadius: 12))
                        .accessibilityIdentifier("maskedPreview")
                    Toggle("He revisado el texto", isOn: $accepted).frame(minHeight: 44)
                        .accessibilityIdentifier("confirmPreview")
                    Group {
                        Button {
                            UIPasteboard.general.setItems([["public.utf8-plain-text": masked]],
                                options: [.localOnly: true, .expirationDate: Date().addingTimeInterval(120)])
                            copied = true
                        } label: { Text(copied ? "Texto copiado" : "Copiar texto").frame(maxWidth: .infinity) }
                        .buttonStyle(.borderedProminent).tint(Color.copy).foregroundStyle(.white)
                        ShareLink(item: masked) { Text("Compartir texto").frame(maxWidth: .infinity) }
                            .buttonStyle(.bordered)
                    }.disabled(!accepted).controlSize(.large)
                    Button("Editar") { masked = ""; accepted = false; copied = false }
                        .frame(maxWidth: .infinity, minHeight: 44)
                }
            }.font(.inter(16)).padding(20)
        }
        .scrollDismissesKeyboard(.immediately)
        .autocorrectionDisabled().textInputAutocapitalization(.never)
        .navigationTitle(masked.isEmpty ? "Ocultar datos" : "Vista previa")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func review() {
        focused = false
        warning = "Comprueba que cada término aparezca en el texto y que el texto no supere 64 KB."
        guard !source.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            warning = "Escribe el texto que quieres revisar."
            return
        }
        guard source.utf8.count <= 65536, terms.utf8.count <= 8192 else { return }
        let bytes = Array(source.precomposedStringWithCanonicalMapping.utf8)
        let extra = Array(terms.precomposedStringWithCanonicalMapping.utf8) + [UInt8(0)]
        var result = [UInt8](repeating: 0, count: 65536)
        let length = x7_review(bytes, Int32(bytes.count), extra, Int32(extra.count - 1), &result, 65536)
        if length == 0 { warning = "No se ocultó ningún dato. Añade los términos que quieras ocultar." }
        guard length > 0 else { return }
        warning = ""
        masked = String(decoding: result.prefix(Int(length)), as: UTF8.self)
    }
}
