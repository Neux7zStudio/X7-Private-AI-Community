import SwiftUI
import PhotosUI
import UniformTypeIdentifiers

enum ShieldPage: String, Identifiable {
    case home = "X7 Shield"
    case privacy = "Privacidad"
    case attached = "Analizar adjunto"
    case message = "Analizar mensaje"
    case link = "Comprobar enlace"
    case incident = "Creo que me han hackeado"
    var id: String { rawValue }
}

struct ShieldView: View {
    @ObservedObject var session: ChatSession
    let page: ShieldPage
    var external: Attachment?
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @AppStorage("reviewFiles") private var reviewFiles = false

    var body: some View {
        NavigationStack {
            Group {
                if page == .privacy { PrivacyView(session: session) }
                else if let rules = ShieldRules.shared {
                    switch page {
                    case .message: ShieldScan(session: session, rules: rules)
                    case .link: ShieldScan(session: session, rules: rules, linkOnly: true)
                    case .attached:
                        ShieldScan(session: session, rules: rules, initial: external ?? session.attachment)
                    case .incident: IncidentGuide(rules: rules)
                    default:
                        List {
                            Section {
                                NavigationLink {
                                    ShieldScan(session: session, rules: rules)
                                } label: { Label("Analizar una posible estafa", systemImage: "text.bubble") }
                                NavigationLink {
                                    ShieldScan(session: session, rules: rules, linkOnly: true)
                                } label: { Label("Comprobar un enlace", systemImage: "link") }
                                NavigationLink {
                                    ShieldScan(session: session, rules: rules, files: true)
                                } label: { Label("Captura, QR o documento", systemImage: "qrcode.viewfinder") }
                                NavigationLink {
                                    ShieldScan(session: session, rules: rules, files: true, audio: true)
                                } label: { Label("Analizar una nota de voz", systemImage: "waveform") }
                                if let item = session.attachment {
                                    NavigationLink {
                                        ShieldScan(session: session, rules: rules, initial: item)
                                    } label: { Label("Revisar el adjunto del chat", systemImage: "paperclip") }
                                }
                            } header: {
                                Text("Revisa lo que te envían sin abrir enlaces. El análisis se queda en el dispositivo y fuera del historial.")
                                    .font(.inter(14)).textCase(nil).padding(.bottom, 8)
                            }
                            Section {
                                NavigationLink { PrivacyView(session: session) } label: { Label("Revisar mi privacidad", systemImage: "lock") }
                                NavigationLink { IncidentGuide(rules: rules) } label: { Label("Creo que me han hackeado", systemImage: "lifepreserver") }
                            }
                            Section {
                                Toggle("Revisar archivos al abrirlos con X7", isOn: $reviewFiles).tint(.leaf)
                            } header: { Text("Compartir con X7").textCase(nil) }
                            footer: {
                                Text("Las notas de voz y los archivos abiertos antes de preparar el chat se revisan con Shield. X7 solo revisa lo que eliges compartir.")
                            }
                        }
                        .scrollContentBackground(.hidden).background(Color.panel)
                    }
                } else { Text("No se han podido cargar las reglas locales.") }
            }
            .navigationTitle(page.rawValue).navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Cerrar") { dismiss() } }
        }
        .font(.inter(16))
        .foregroundStyle(Color.copy)
        .overlay { if phase == .background { Color.white.ignoresSafeArea() } }
    }
}

private struct ShieldScan: View {
    @ObservedObject var session: ChatSession
    let rules: ShieldRules
    var initial: Attachment?
    var linkOnly = false
    var files = false
    var audio = false
    @State private var reader: Task<Attachment, Error>?
    @State private var editing = false
    @State private var input = ""
    @State private var item: Attachment?
    @State private var report: ShieldResult?
    @State private var busy = false
    @State private var error = ""
    @State private var opinion = ""
    @State private var thinking = false
    @State private var picking = false
    @State private var importing = false
    @State private var selection: PhotosPickerItem?
    @FocusState private var focused: Bool
    @Environment(\.scenePhase) private var phase

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                if busy { ProgressView(audio ? "Transcribiendo con Whisper en el dispositivo…" : "Analizando en el dispositivo…") }
                else if let report, let item, !editing { review(report, item) }
                else if audio && !editing {
                    Text("Whisper transcribe en este dispositivo los primeros 2 minutos de una nota de hasta 16 MB. No usa el micrófono ni guarda la transcripción en el historial.")
                        .foregroundStyle(Color.muted)
                    Button("Seleccionar audio") { importing = true }.buttonStyle(PrimaryButton())
                } else if files && !editing {
                    Text("Elige una captura, una foto con un QR, un PDF o un archivo de texto local de hasta 16 MB. X7 no abre los enlaces.").foregroundStyle(Color.muted)
                    Button("Seleccionar foto") { picking = true }.buttonStyle(PrimaryButton())
                    Button("Abrir un archivo") { importing = true }.frame(maxWidth: .infinity, minHeight: 48)
                } else if initial == nil || editing {
                    Text("Omite contraseñas, códigos y números de cuenta. No se consultará ninguna web.").font(.inter(14)).foregroundStyle(Color.muted)
                    TextField(linkOnly ? "https://ejemplo.com" : "Pega el mensaje sospechoso", text: $input, axis: .vertical)
                        .accessibilityIdentifier("shieldInput").lineLimit((linkOnly ? 2 : 5)...9)
                        .autocorrectionDisabled().textInputAutocapitalization(.never).focused($focused)
                        .padding(14).background(Color.panel, in: RoundedRectangle(cornerRadius: 16))
                    Button("Analizar en el dispositivo") {
                        focused = false
                        let text = input.trimmingCharacters(in: .whitespacesAndNewlines)
                        if text.isEmpty || text.utf16.count > 12000 { error = "Escribe entre 1 y 12 000 caracteres." }
                        else { editing = false; opinion = ""; inspect(Attachment(name: "Texto", text: text)) }
                    }.buttonStyle(PrimaryButton())
                }
                if !error.isEmpty { Text(error).font(.inter(14)).foregroundStyle(Color.amber) }
            }
            .frame(maxWidth: 580, alignment: .leading).padding(20)
        }
        .navigationTitle(linkOnly ? "Comprobar enlace" : "Análisis local")
        .onAppear { if let initial, report == nil && !busy { inspect(initial) } }
        .fileImporter(isPresented: $importing, allowedContentTypes: audio ? [.audio] : [.image, .pdf, .plainText, .json, .commaSeparatedText]) { result in
            guard case .success(let url) = result else { return }
            busy = true
            error = ""
            let note = audio
            let work = Task.detached { try (note ? VoiceNote.read(url) : Attachment.read(url)) }
            reader = work
            Task {
                defer { reader = nil }
                do {
                    let file = try await work.value
                    if !work.isCancelled { inspect(file) }
                } catch { failure() }
            }
        }
        .photosPicker(isPresented: $picking, selection: $selection, matching: .images, preferredItemEncoding: .current)
        .onChange(of: selection) { _, value in
            guard let value else { return }
            busy = true
            Task {
                if let file = try? await value.loadTransferable(type: PhotoInput.self) { inspect(file.item) }
                else { failure() }
                selection = nil
            }
        }
        .task(id: thinking) {
            guard thinking, let item, let report else { return }
            defer { thinking = false }
            var evidence = item
            if report.qrCount > 0 {
                let summary = ["Revisión local de QR", report.title] + report.domains + report.reasons + [report.advice]
                evidence = Attachment(name: "Resultado de Shield", text: (summary + [report.recognized]).joined(separator: "\n"))
            } else if !report.recognized.isEmpty {
                evidence = Attachment(name: "Texto reconocido", text: report.recognized)
            }
            let prompt = rules.prompt + "\nSeñales locales que debes contrastar: " + report.reasons.joined(separator: " ")
            do { opinion = try await session.shieldReview(evidence, instructions: prompt) }
            catch { self.error = "No se pudo completar el análisis con Qwen. Prueba con un texto o una imagen más breve." }
        }
        .onDisappear { reader?.cancel(); if thinking { x7_interrupt(true) } }
        .onChange(of: phase) { _, value in if value == .background && thinking { x7_interrupt(true) } }
    }

    private func failure() {
        busy = false
        error = audio ? LocalError.voiceNote.rawValue : "No se pudo analizar. Elige un texto, una imagen o un PDF local de hasta 16 MB."
    }

    private func inspect(_ file: Attachment) {
        busy = true
        error = ""
        let config = rules
        let single = linkOnly
        Task {
            do {
                report = try await Task.detached { try config.inspect(file, linkOnly: single) }.value
                item = file
                busy = false
            } catch { failure() }
        }
    }

    @ViewBuilder private func review(_ result: ShieldResult, _ file: Attachment) -> some View {
        let extracted = file.transcript ? file.text : result.recognized
        if result.partial || file.partial {
            Text(file.transcript ? "Transcripción parcial · hasta 2 minutos, puede faltar voz" : "Lectura parcial · solo la parte disponible").foregroundStyle(Color.amber)
        }
        if !extracted.isEmpty {
            Text(file.transcript ? "Whisper · Nota de voz" : "Texto de la imagen").font(.inter(14)).foregroundStyle(Color.action)
        }
        if result.qrCount > 0 { Text("Códigos QR leídos · \(result.qrCount)").font(.inter(14)).foregroundStyle(Color.action) }
        Text(result.title).font(.titleFace(24))
            .foregroundStyle(result.high ? Color(hex: 0xB72936) : result.reasons.isEmpty ? Color.copy : Color.amber)
        if !result.domains.isEmpty {
            Text("Dominios visibles").font(.inter(14)).foregroundStyle(Color.muted)
            Text(verbatim: result.domains.joined(separator: "\n")).font(.measure)
        }
        ForEach(result.reasons, id: \.self) { reason in
            Label(reason, systemImage: "exclamationmark.circle").font(.inter(15))
        }
        Text(result.advice).font(.inter(16).weight(.semibold))
        Text("Reglas locales de texto y enlaces. No se han abierto enlaces ni comprobado su reputación.").font(.inter(13)).foregroundStyle(Color.muted)
        if !extracted.isEmpty {
            Text(verbatim: String(extracted.prefix(230)) + (extracted.count > 230 ? "…" : ""))
                .font(.inter(15)).padding(12).frame(maxWidth: .infinity, alignment: .leading)
                .background(Color.panel, in: RoundedRectangle(cornerRadius: 12))
            Text("Puede haber errores de lectura. Al corregir, solo se revisará el texto.").font(.inter(13)).foregroundStyle(Color.muted)
            Button("Revisar y corregir texto") { input = extracted; editing = true; error = "" }
                .foregroundStyle(Color.action).frame(minHeight: 44).disabled(thinking)
        }
        if thinking { ProgressView("Analizando con Qwen en este dispositivo…") }
        else if !opinion.isEmpty {
            Text("Opinión de la IA · Puede equivocarse").font(.titleFace(16))
            Text(verbatim: rules.opinion(opinion))
        } else if session.ready && !session.replying && (file.photo == nil || Model.hasVision || !extracted.isEmpty || result.qrCount > 0) {
            let title = result.qrCount > 0 ? "Explicar el resultado con Qwen" :
                (file.photo == nil || !extracted.isEmpty ? "Pedir una segunda opinión a Qwen" : "Analizar imagen con Qwen")
            Button(title) {
                error = ""
                thinking = true
            }.buttonStyle(PrimaryButton())
        } else { Text("Con el modelo local preparado podrás pedir una segunda opinión.").font(.inter(13)).foregroundStyle(Color.muted) }
        NavigationLink("Ya he interactuado con el mensaje") { IncidentGuide(rules: rules) }
            .foregroundStyle(Color.action).frame(minHeight: 44).disabled(thinking)
        if initial == nil {
            Button("Nuevo análisis") { report = nil; item = nil; input = ""; opinion = ""; error = "" }
                .frame(minHeight: 44).disabled(thinking)
        }
    }
}

private struct IncidentGuide: View {
    let rules: ShieldRules
    var body: some View {
        List(rules.incidents, id: \.title) { incident in
            NavigationLink(incident.title) {
                ScrollView {
                    VStack(alignment: .leading, spacing: 18) {
                        Text(incident.title).font(.titleFace(21))
                        ForEach(incident.steps.indices, id: \.self) { i in
                            Text("\(i + 1).  \(incident.steps[i])")
                        }
                    }.padding(20)
                }.navigationTitle("Pasos recomendados")
            }
        }.navigationTitle("¿Qué ha ocurrido?")
    }
}

private struct PrivacyView: View {
    @ObservedObject var session: ChatSession
    @EnvironmentObject private var access: AppAccess
    @State private var importing = false
    @State private var busy = false
    @State private var report: PrivacyReport?
    @State private var error = false
    @Environment(\.openURL) private var openURL

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text("Privacidad de X7").font(.titleFace(20))
                NavigationLink { ProtectedTextView(initial: session.draft) } label: {
                    Label("Ocultar datos", systemImage: "text.magnifyingglass")
                }.frame(minHeight: 44).foregroundStyle(Color.action)
                Button { access.authenticate(change: !access.enabled) } label: {
                    Label(access.enabled ? "Desactivar bloqueo de X7" : "Activar bloqueo de X7", systemImage: "lock")
                }.foregroundStyle(Color.action).disabled(access.busy).frame(minHeight: 44)
                Text("Al volver a X7, usa Face ID, Touch ID o el código del dispositivo.").font(.inter(14)).foregroundStyle(Color.muted)
                if !access.message.isEmpty { Text(access.message).foregroundStyle(Color.amber) }
                Divider()
                Text("Historial cifrado en este dispositivo. Los análisis de Shield se descartan al cerrar.")
                Button("Revisar permisos de X7") {
                    if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
                }.foregroundStyle(Color.action).frame(minHeight: 44)
                Divider()
                Text("Informe de privacidad de las apps").font(.titleFace(20))
                if let report {
                    if report.skipped > 0 { Text("Lectura parcial. Registros omitidos · \(report.skipped)").foregroundStyle(Color.amber) }
                    stats("Accesos a datos y sensores", report.accesses, [])
                    stats("Contactos con dominios", report.domains, report.flagged)
                    Text("La marca «Posible seguimiento» procede del informe de Apple. Un contacto puede deberse a contenido externo mostrado por la app. Por sí solo no demuestra espionaje.")
                        .font(.inter(13)).foregroundStyle(Color.muted)
                    Button("Descartar informe") { self.report = nil }.frame(minHeight: 44)
                } else {
                    Text("En Ajustes → Privacidad y seguridad, abre el informe de privacidad de las apps. Actívalo y deja que recoja actividad. Usa Compartir y guarda el informe en el dispositivo.")
                    Text("Elige el archivo NDJSON de hasta 16 MB para resumir los datos disponibles de los últimos siete días. X7 no guarda el informe ni puede descartar una infección.")
                        .font(.inter(14)).foregroundStyle(Color.muted)
                    if busy { ProgressView("Leyendo informe…") }
                    else { Button("Abrir informe de Apple") { importing = true }.buttonStyle(PrimaryButton()) }
                    if error { Text("No se reconoció el informe. Elige la exportación local original de Apple.").foregroundStyle(Color.amber) }
                }
            }.frame(maxWidth: 580, alignment: .leading).padding(20)
        }.navigationTitle("Privacidad")
        .fileImporter(isPresented: $importing, allowedContentTypes: [.data]) { result in
            guard case .success(let url) = result else { return }
            busy = true
            error = false
            Task {
                report = try? await Task.detached { try PrivacyReport.read(url) }.value
                error = report == nil
                busy = false
            }
        }
    }

    @ViewBuilder private func stats(_ title: String, _ groups: [String: Int], _ flagged: Set<String>) -> some View {
        if !groups.isEmpty {
            Text(title).font(.titleFace(16))
            if groups.count > 20 { Text("Se muestran los 20 más frecuentes de \(groups.count).").font(.inter(13)) }
            ForEach(groups.keys.sorted { groups[$0, default: 0] > groups[$1, default: 0] }.prefix(20), id: \.self) { key in
                VStack(alignment: .leading, spacing: 4) {
                    HStack { Text(verbatim: key).font(.inter(14)); Spacer(); Text("\(groups[key, default: 0])").font(.measure) }
                    if flagged.contains(key) { Text("Posible seguimiento").font(.inter(13)).foregroundStyle(Color.amber) }
                }
            }
        }
    }
}
