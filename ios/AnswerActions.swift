import EventKitUI
import SwiftUI

struct AnswerActions: View {
    let answer: String
    @Environment(\.openURL) private var openURL
    @State private var review = false
    @State private var showEvent = false
    @State private var mailError = false

    var body: some View {
        Menu {
            Button { review = true } label: { Label("Ocultar datos", systemImage: "lock") }
            Section("Solo se comparte la respuesta. Otra app puede sincronizarla.") {
                Button {
                    guard let body = answer.addingPercentEncoding(withAllowedCharacters: .alphanumerics),
                          let url = URL(string: "mailto:?body=" + body) else { mailError = true; return }
                    openURL(url) { accepted in if !accepted { mailError = true } }
                } label: { Label("Redactar correo", systemImage: "envelope") }
                Button { showEvent = true } label: { Label("Preparar evento", systemImage: "calendar.badge.plus") }
                ShareLink(item: answer) { Label("Compartir texto", systemImage: "square.and.arrow.up") }
            }
        } label: {
            Image(systemName: "square.and.arrow.up").frame(width: 44, height: 44)
        }
        .accessibilityLabel("Usar en otra app")
        .sheet(isPresented: $review) { ReviewSheet(text: answer) }
        .sheet(isPresented: $showEvent) { EventDraft(text: answer) { showEvent = false } }
        .alert("No se pudo abrir el correo", isPresented: $mailError) {
            Button("Cerrar", role: .cancel) {}
        } message: { Text("Configura una app de correo o utiliza Compartir texto.") }
    }
}

private struct EventDraft: UIViewControllerRepresentable {
    let text: String
    let close: () -> Void

    final class Coordinator: NSObject, EKEventEditViewDelegate {
        let close: () -> Void
        init(close: @escaping () -> Void) { self.close = close }
        func eventEditViewController(_ controller: EKEventEditViewController, didCompleteWith action: EKEventEditViewAction) {
            close()
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator(close: close) }
    func makeUIViewController(context: Context) -> EKEventEditViewController {
        let store = EKEventStore()
        let editor = EKEventEditViewController()
        let event = EKEvent(eventStore: store)
        event.title = String(text.prefix(while: { !$0.isNewline }).prefix(80))
        event.notes = text
        editor.eventStore = store
        editor.event = event
        editor.editViewDelegate = context.coordinator
        return editor
    }
    func updateUIViewController(_ controller: EKEventEditViewController, context: Context) {}
}
