import SwiftUI
import UIKit
import PhotosUI
import UniformTypeIdentifiers

@main
struct PrivateAI: App {
    var body: some Scene {
        WindowGroup {
            AccessRoot()
                .tint(.action)
                .preferredColorScheme(.light)
        }
    }
}

struct ChatView: View {
    @ObservedObject var session: ChatSession
    @EnvironmentObject private var access: AppAccess
    @State private var reviewDraft = false
    @StateObject private var voice = Dictation()
    @Environment(\.scenePhase) private var phase
    @FocusState private var keyboard: Bool
    @State private var showModel = false
    @State private var shieldPage: ShieldPage?
    @State private var externalFile: Attachment?
    @State private var pendingPage: ShieldPage?
    @State private var pendingModel = false
    @State private var modelsOnly = false
    @AppStorage("reviewFiles") private var reviewFiles = false
    @State private var showHistory = false
    @State private var hideSidebar = false
    @State private var importing = false
    @State private var pickingPhoto = false
    @State private var photo: PhotosPickerItem?
    @State private var vision = false
    @State private var preview = false
    @State private var replacement: String?
    @State private var removing: Chat?
    @State private var metrics: Turn?

    var body: some View {
        GeometryReader { bounds in
            let wide = UIDevice.current.userInterfaceIdiom == .pad && bounds.size.width >= 760
            let showHeader = !keyboard || bounds.size.height >= 210
            HStack(spacing: 0) {
                if wide && !hideSidebar && session.ready && !showHistory {
                    VStack(alignment: .leading, spacing: 8) {
                        Button { keyboard = false; session.select() } label: {
                            Label("Nuevo chat", systemImage: "square.and.pencil").font(.titleFace(16))
                        }.frame(minHeight: 48).padding(.leading, 60).disabled(session.replying || session.reading || voice.busy)
                            .accessibilityLabel("Iniciar conversación")
                        historyList
                    }
                    .frame(width: 260)
                    .background(Color.panel)
                }
                VStack(spacing: 0) {
                    if showHeader { header }
                    if !session.warning.isEmpty {
                        Text(session.warning).font(.inter(13)).foregroundStyle(Color(hex: 0x9E510A)).padding(8)
                    }
                    if session.ready && !session.current.turns.isEmpty { messages }
                    else { welcome }
                    if session.ready { editor }
                }
                .frame(maxWidth: session.ready ? 720 : 560)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            .overlay(alignment: .topLeading) {
                if showHeader {
                    Button {
                        keyboard = false
                        if wide && session.ready { hideSidebar.toggle() } else { showHistory = true }
                    } label: {
                        Image(systemName: wide ? "sidebar.left" : "line.3.horizontal")
                            .frame(width: 48, height: 48).contentShape(Rectangle())
                    }
                    .buttonStyle(.plain).padding(.leading, 8).disabled(session.replying || session.reading || voice.busy)
                    .accessibilityLabel(wide && !hideSidebar && session.ready ? "Ocultar historial" : "Historial de chats")
                }
            }
        }
        .font(.inter(16))
        .foregroundStyle(Color.copy)
        .background(Color.white.ignoresSafeArea())
        .overlay { if phase == .background { Color.white.ignoresSafeArea() } }
        .onAppear { session.start() }
        .onChange(of: phase) { _, value in
            if value != .active && voice.recording { voice.cancel() }
            if value == .background { voice.cancel() }
        }
        .onChange(of: session.current.id) { _, _ in voice.cancel(); voice.warning = "" }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.data]) { result in
            defer { vision = false }
            guard case .success(let url) = result else { return }
            if session.ready { session.attach(file: url, vision: vision) }
            else { session.prepare(source: url) }
        }
        .photosPicker(isPresented: $pickingPhoto, selection: $photo, matching: .images, preferredItemEncoding: .current)
        .onChange(of: photo) { _, value in
            if let value { session.attach(photo: value); photo = nil }
        }
        .onChange(of: access.pendingFile, initial: true) { _, file in
            guard let url = file, !access.locked else { return }
            access.pendingFile = nil
            let audio = VoiceNote.accepts(url)
            let useShield = reviewFiles || audio || !session.ready
            if useShield && shieldPage == nil && !showHistory && !showModel && !session.reading && !session.replying && !voice.busy {
                session.reading = true
                Task {
                    defer { session.reading = false }
                    do {
                        externalFile = try await Task.detached {
                            try (audio ? VoiceNote.read(url) : Attachment.read(url))
                        }.value
                        shieldPage = .attached
                    } catch { session.warning = audio ? LocalError.voiceNote.rawValue : "No se pudo abrir el archivo local con Shield." }
                }
            } else if !useShield && session.attachment == nil && session.draft.isEmpty && !session.replying && !voice.busy { session.attach(file: url) }
            else { session.attachmentError = "Termina el mensaje actual antes de abrir otro archivo." }
        }
        .sheet(isPresented: $reviewDraft) { ReviewSheet(text: session.draft) }
        .sheet(isPresented: $preview) {
            NavigationStack {
                ScrollView {
                    if let image = session.attachment?.photo {
                        Image(decorative: image, scale: 1).resizable().scaledToFit()
                    } else { Text(session.attachment?.text ?? "").padding() }
                }.navigationTitle("Vista previa").navigationBarTitleDisplayMode(.inline)
                .toolbar { Button("Cerrar") { preview = false } }
            }
        }
        .sheet(isPresented: $showModel, onDismiss: { modelsOnly = false }) {
            HardwareView(session: session, modelsOnly: modelsOnly)
        }
        .sheet(item: $shieldPage, onDismiss: { externalFile = nil }) { page in
            ShieldView(session: session, page: page, external: externalFile)
        }
        .sheet(isPresented: $showHistory, onDismiss: {
            if let pendingPage { shieldPage = pendingPage; self.pendingPage = nil }
            if pendingModel { showModel = true; pendingModel = false }
        }) { history }
        .alert("Rendimiento", isPresented: Binding(get: { metrics != nil },
                                                  set: { if !$0 { metrics = nil } }), presenting: metrics) { _ in
            Button("Cerrar", role: .cancel) {}
        } message: { turn in
            Text(String(format: "Primer token  %.2f s\nTiempo total  %.2f s\nGeneración  %.1f tokens/s",
                        locale: Locale(identifier: "es_ES"), turn.firstMs / 1000, turn.totalMs / 1000, turn.speed))
        }
        .alert("¿Sustituir el borrador?", isPresented: Binding(get: { replacement != nil },
                                                              set: { if !$0 { replacement = nil } })) {
            Button("Cancelar", role: .cancel) {}
            Button("Sustituir") { session.draft = replacement ?? ""; keyboard = true }
        }
    }

    private var header: some View {
        HStack {
            Color.clear.frame(width: 48, height: 48)
            Spacer()
            Button { keyboard = false; showModel = true } label: {
                HStack(spacing: 5) {
                    Text(session.current.temporary ? "Chat temporal" : "X7 Private AI").font(.titleFace(17)).lineLimit(1).minimumScaleFactor(0.75)
                    Image(systemName: "chevron.down").font(.caption).foregroundStyle(Color.muted)
                }.frame(minHeight: 48).contentShape(Rectangle())
            }.accessibilityHint("Abrir los ajustes del modelo")
            Spacer()
            Button { keyboard = false; session.select() } label: {
                Image(systemName: "square.and.pencil").frame(width: 48, height: 48).contentShape(Rectangle())
            }.disabled(!session.ready || session.replying).accessibilityLabel("Nuevo chat")
                .opacity(session.ready ? 1 : 0)
        }
        .buttonStyle(.plain)
        .padding(.horizontal, 8).padding(.bottom, 4)
    }

    private var welcome: some View {
        GeometryReader { bounds in
            let compact = keyboard || bounds.size.height < 340
            ScrollView {
                VStack(spacing: 12) {
                    Spacer(minLength: 8)
                    VStack(spacing: 12) {
                        if !keyboard || !session.ready {
                            X7Mark().frame(width: compact ? 56 : 74, height: compact ? 20 : 26)
                                .padding(.bottom, compact ? 0 : 6)
                        }
                        Text(welcomeTitle).font(.titleFace(compact ? 23 : 28)).tracking(-0.7)
                            .multilineTextAlignment(.center)
                        if session.ready && !keyboard && session.attachment == nil && !voice.busy && !session.reading {
                            ViewThatFits(in: .horizontal) {
                                HStack(spacing: 8) { examples }.fixedSize(horizontal: true, vertical: false)
                                VStack(spacing: 4) { examples }
                            }.padding(.top, compact ? 0 : 10)
                        }
                    }.frame(maxWidth: .infinity)
                    if session.ready {
                        Spacer(minLength: 8)
                    } else {
                        Text(session.status).multilineTextAlignment(.center).foregroundStyle(Color.muted)
                        if let asset = session.downloading, session.downloadPercent < 100 {
                            Text("\(session.downloadPercent) %  ·  \(asset.downloadLabel)").font(.measure).padding(.top, 10)
                            ProgressView(value: Double(session.downloadPercent), total: 100)
                                .tint(Color.action).padding(.horizontal, 16)
                                .accessibilityLabel(welcomeTitle)
                        } else if session.working {
                            ProgressView().tint(Color.action).padding(.top, 6)
                                .accessibilityLabel(session.status)
                        }
                        Button { openShield(.home) } label: {
                            Label("Usar X7 Shield sin descargar Qwen", systemImage: "shield")
                                .font(.inter(15).weight(.medium)).padding(.horizontal, 16).frame(minHeight: 46)
                                .foregroundStyle(Color.action).background(Color.panel, in: Capsule())
                        }.accessibilityIdentifier("shieldStart")
                        Spacer(minLength: 10)
                        if session.downloading != nil && session.downloadPercent < 100 {
                            Button("Pausar descarga") { session.pauseDownload() }.frame(minHeight: 44)
                        } else if !session.working {
                            if Model.hasModel {
                                Button("Volver a intentar") { session.prepare() }.buttonStyle(PrimaryButton())
                            } else {
                                TrialNotice()
                                Text("Descarga desde Hugging Face sin registrarte. Necesitas Wi-Fi y 4 GB libres. Whisper ya viene incluido.")
                                    .font(.inter(14)).foregroundStyle(Color.muted).multilineTextAlignment(.center)
                                Button(ModelAsset.chat.title) { session.download(.chat) }.buttonStyle(PrimaryButton())
                                Button("Ya tengo el archivo") { importing = true }.frame(minHeight: 44)
                                if ModelAsset.chat.bytes > 0 || ModelAsset.photos.bytes > 0 {
                                    Button("Borrar descarga parcial") { session.discardDownload(.chat) }.frame(minHeight: 44)
                                }
                            }
                        } else if session.measuring {
                            Text("X7 compara los procesadores con texto de ejemplo. Puede tardar unos minutos. Puedes repetir la prueba desde Modelo local.")
                                .font(.inter(14)).foregroundStyle(Color.muted).multilineTextAlignment(.center)
                            Button("Abrir el chat ahora") { session.skip() }.frame(minHeight: 44)
                        }
                    }
                }
                .padding(.horizontal, 14).padding(.bottom, compact ? 4 : 16)
                .frame(minHeight: bounds.size.height)
            }.scrollDismissesKeyboard(.interactively)
        }
    }

    private var welcomeTitle: String {
        if session.ready { return "¿En qué te ayudo?" }
        if let asset = session.downloading {
            if asset == .photos { return "Activando fotos" }
            if session.downloadPercent == 100 { return "Instalando el modelo" }
            return session.downloadingVision ? "1 de 2 · Visión" : "2 de 2 · Chat"
        }
        if session.measuring { return "Ajustando el motor" }
        if session.working { return "Preparando el chat" }
        return Model.hasModel ? "No se pudo iniciar" : "Tu IA sin conexión"
    }

    @ViewBuilder private var examples: some View {
        example("pencil.line", .action, "Redactar", "Ayúdame a redactar un correo sobre ")
        example("doc.text", .leaf, "Resumir", "Resume los puntos clave de este texto.\n\n")
        example("lightbulb", .amber, "Ideas", "Dame tres ideas para ")
    }

    private func example(_ icon: String, _ color: Color, _ title: String, _ text: String) -> some View {
        Button {
            if session.draft.isEmpty { session.draft = text; keyboard = true }
            else { replacement = text }
        } label: {
            HStack(spacing: 6) {
                Image(systemName: icon).foregroundStyle(color).font(.system(size: 16))
                Text(title).font(.inter(13))
            }
            .padding(.horizontal, 12).frame(minHeight: 40)
            .overlay(Capsule().stroke(Color.border))
            .frame(minHeight: 44).contentShape(Rectangle())
        }.buttonStyle(.plain)
    }

    private var addFile: some View {
        Menu {
            Button { keyboard = false; reviewDraft = true } label: { Label("Ocultar datos", systemImage: "lock") }
            Section("Un archivo por mensaje · Hasta 16 MB") {
                if Model.hasVision {
                    Button { keyboard = false; pickingPhoto = true } label: { Label("Elegir foto", systemImage: "photo") }
                }
                Button { keyboard = false; vision = false; importing = true } label: {
                    Label("Elegir archivo", systemImage: "doc")
                    Text("PDF, TXT, MD, CSV o JSON")
                }
                PasteButton(payloadType: String.self) { values in
                    if let text = values.first, let item = try? Attachment.document("Texto pegado", text) {
                        session.attachment = item
                        session.attachmentError = ""
                    }
                }
            }
            Menu {
                if session.skill != nil { Button("Quitar habilidad") { session.skill = nil } }
                ForEach(ChatSkill.builtIn) { skill in
                    Button { session.skill = skill } label: {
                        if session.skill?.id == skill.id { Label(skill.name, systemImage: "checkmark") }
                        else { Text(skill.name) }
                    }
                }
            } label: { Label("Habilidades", systemImage: "square.grid.2x2") }
            if !Model.hasVision || session.attachmentError == LocalError.vision.rawValue {
                Section("Para analizar imágenes y PDF sin texto, descarga el complemento desde Hugging Face por Wi-Fi. Las fotos se procesan en tu dispositivo.") {
                    Button(ModelAsset.photos.title) { keyboard = false; session.download(.photos) }
                    Button("Ya tengo el archivo de fotos") { keyboard = false; vision = true; importing = true }
                    if ModelAsset.photos.bytes > 0 {
                        Button("Borrar descarga parcial") { session.discardDownload(.photos) }
                    }
                }
            }
        } label: {
            Image(systemName: "plus").font(.title3).foregroundStyle(Color.copy).frame(width: 46, height: 46)
        }.accessibilityLabel("Adjuntar").disabled(session.reading || session.replying)
    }

    @ViewBuilder private var attachmentBar: some View {
        if session.reading {
            ProgressView("Preparando en el dispositivo…").font(.inter(13))
        } else if let item = session.attachment {
            HStack(spacing: 8) {
                Button { preview = true } label: {
                    HStack {
                        if let image = item.photo {
                            Image(decorative: image, scale: 1).resizable().scaledToFill()
                                .frame(width: 42, height: 42).clipped().clipShape(RoundedRectangle(cornerRadius: 6))
                        } else { Image(systemName: "doc.text").frame(width: 42) }
                        VStack(alignment: .leading, spacing: 3) {
                            Text(item.name).font(.inter(14).weight(.semibold)).lineLimit(1)
                            Text(item.detail).font(.inter(12)).foregroundStyle(item.partial ? Color.action : Color.muted)
                        }
                        Spacer()
                    }
                }.buttonStyle(.plain)
                Button { keyboard = false; shieldPage = .attached } label: {
                    Image(systemName: "shield").foregroundStyle(Color.action).frame(width: 44, height: 44)
                }.accessibilityLabel("Analizar con X7 Shield")
                Button { session.attachment = nil } label: {
                    Image(systemName: "xmark").frame(width: 44, height: 44)
                }.accessibilityLabel("Quitar adjunto")
            }.padding(6).background(Color.panel, in: RoundedRectangle(cornerRadius: 12))
        }
        if !session.attachmentError.isEmpty {
            HStack {
                Text(session.attachmentError).font(.inter(13))
                Button("Cerrar") { session.attachmentError = "" }
            }
        }
    }

    private var editor: some View {
        VStack(spacing: 10) {
            if let skill = session.skill {
                HStack {
                    Button { session.skill = nil } label: {
                        HStack(spacing: 8) {
                            Image(systemName: "square.grid.2x2")
                            Text(skill.name)
                            Image(systemName: "xmark")
                        }.font(.inter(13)).padding(.horizontal, 12).frame(minHeight: 36)
                            .background(Color.panel, in: Capsule())
                            .frame(minHeight: 44)
                    }.accessibilityLabel("Quitar habilidad \(skill.name)").disabled(session.replying)
                    Spacer()
                }
            }
            attachmentBar
            if !voice.warning.isEmpty {
                HStack {
                    Text(voice.warning).font(.inter(13))
                    Button("Cerrar") { voice.warning = "" }
                }
            }
            if voice.busy {
                HStack {
                    Button { voice.cancel() } label: {
                        Image(systemName: "xmark").frame(width: 44, height: 44)
                    }.accessibilityLabel("Cancelar dictado")
                    Text(voice.recording ? "Escuchando · \(voice.seconds) / 30 s" : "Transcribiendo…")
                        .font(.inter(14).weight(.semibold))
                    Spacer()
                    if voice.recording {
                        Button { voice.finish(session) } label: {
                            Image(systemName: "checkmark").frame(width: 44, height: 44)
                        }.accessibilityLabel("Terminar y transcribir")
                    }
                }.padding(6).background(Color.panel, in: Capsule())
            } else { composer }
            if !keyboard {
                Group {
                    if session.current.temporary {
                        Label("Sin historial · Se borra al salir de X7 o cambiar de chat", systemImage: "lock")
                    } else if session.current.turns.isEmpty {
                        Label("Tus chats se quedan en este dispositivo", systemImage: "lock")
                    } else { Text("La IA puede equivocarse. Comprueba los datos.") }
                }.font(.inter(11.5)).foregroundStyle(Color.muted).multilineTextAlignment(.center)
            }
        }.padding(.horizontal, 14).padding(.vertical, 8)
    }

    private func sendFromComposer() {
        let request = session.draft.lowercased().folding(options: .diacriticInsensitive, locale: Locale(identifier: "es_ES"))
            .replacingOccurrences(of: "[¿?¡!,.:]", with: "", options: .regularExpression)
            .replacingOccurrences(of: "^x7 ", with: "", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        switch request {
        case "hay algo sospechoso en mi movil", "como puedo mejorar mi privacidad", "revisar mi privacidad":
            openShield(.privacy)
        case "creo que me han hackeado", "me han hackeado": openShield(.incident)
        case "este correo es una estafa", "este mensaje es una estafa", "analizar una posible estafa":
            openShield(session.attachment == nil ? .message : .attached)
        case "comprobar un enlace": openShield(.link)
        case "shield", "abrir shield": openShield(.home)
        default: session.send()
        }
    }

    private var composer: some View {
        let canSend = session.attachment != nil || !session.draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        let record = !session.replying && !canSend
        let disabled = session.replying ? session.stopping : session.reading
        return HStack(alignment: .bottom, spacing: 2) {
            addFile
            TextField(session.attachment?.question ?? "Pregunta lo que quieras", text: $session.draft, axis: .vertical)
                .accessibilityIdentifier("composer")
                .focused($keyboard).lineLimit(1...5)
                .autocorrectionDisabled().textInputAutocapitalization(.sentences)
                .padding(.vertical, 12).frame(minHeight: 46)
                .onChange(of: session.draft) { _, value in
                    if value.count > 8000 { session.draft = String(value.prefix(8000)) }
                }
            if canSend && !session.replying {
                Button { keyboard = false; voice.start(session) } label: {
                    Image(systemName: "mic").font(.title3).frame(width: 44, height: 46).contentShape(Rectangle())
                }.disabled(session.reading).accessibilityLabel("Dictar sin conexión")
            }
            Button {
                if session.replying { session.stop() }
                else {
                    keyboard = false
                    if record { voice.start(session) } else { sendFromComposer() }
                }
            } label: {
                Image(systemName: session.replying ? "stop.fill" : (record ? "mic" : "arrow.up"))
                    .font(.system(size: 19, weight: .medium))
                    .foregroundStyle(Color.white)
                    .frame(width: 40, height: 40)
                    .background(Color.copy, in: Circle())
                    .frame(width: 46, height: 46).contentShape(Rectangle())
            }
            .disabled(disabled)
            .accessibilityLabel(session.replying ? "Detener respuesta" : (record ? "Dictar sin conexión" : "Enviar mensaje"))
        }
        .buttonStyle(.plain)
        .padding(5)
        .background {
            RoundedRectangle(cornerRadius: 28).fill(Color.white)
                .shadow(color: Color.black.opacity(0.09), radius: 5, y: 2)
        }
        .overlay(RoundedRectangle(cornerRadius: 28).stroke(Color.border).allowsHitTesting(false))
    }

    private var messages: some View {
        ScrollViewReader { reader in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 22) {
                    ForEach(session.current.turns) { turn in
                        message(turn, last: turn.id == session.current.turns.last?.id)
                    }
                    Color.clear.frame(height: 1).id("end")
                }.padding(.horizontal, 18).padding(.top, 14)
            }
            .scrollDismissesKeyboard(.interactively)
            .defaultScrollAnchor(.bottom)
            .onChange(of: session.current.turns.last?.answer) { _, _ in reader.scrollTo("end", anchor: .bottom) }
            .onChange(of: session.current.turns.count) { _, _ in reader.scrollTo("end", anchor: .bottom) }
        }
    }

    private func message(_ turn: Turn, last: Bool) -> some View {
        let live = last && session.replying
        return VStack(alignment: .leading, spacing: 12) {
            HStack {
                Spacer(minLength: 20)
                VStack(alignment: .leading, spacing: 6) {
                    if let source = turn.source { Label(source, systemImage: "paperclip").font(.inter(13)).foregroundStyle(Color.action) }
                    Text(turn.question)
                }.padding(.horizontal, 15).padding(.vertical, 12)
                    .background(Color.raised, in: RoundedRectangle(cornerRadius: 21))
            }
            HStack(alignment: .top, spacing: 8) {
                if live { ResponseIndicator().frame(width: 24, height: 24) }
                Text(live && turn.answer.isEmpty ? (session.stopping ? "Deteniendo…" : "Leyendo tu mensaje…") : turn.answer)
                    .lineSpacing(5)
                    .textSelection(.enabled)
                    .accessibilityIdentifier("answer")
            }.padding(.top, 6)
            if !live {
                if !turn.status.isEmpty { Text(turn.status).font(.inter(13)).foregroundStyle(Color.muted) }
                if turn.trimmed { Text("Se usaron los mensajes más recientes.").font(.inter(13)).foregroundStyle(Color.muted) }
                HStack(spacing: 0) {
                    if !turn.answer.isEmpty {
                        Button { UIPasteboard.general.setItems([["public.utf8-plain-text": turn.answer]],
                                                               options: [.localOnly: true]) } label: {
                            Image(systemName: "doc.on.doc").frame(width: 44, height: 44)
                        }.accessibilityLabel("Copiar respuesta")
                        AnswerActions(answer: turn.answer)
                    }
                    if last && !session.replying && !voice.busy && turn.source == nil {
                        Button { session.send(retry: true) } label: {
                            Image(systemName: "arrow.clockwise").frame(width: 44, height: 44)
                        }.accessibilityLabel("Regenerar respuesta")
                    }
                    if turn.count > 0 {
                        Button { metrics = turn } label: {
                            Image(systemName: "info.circle").frame(width: 44, height: 44)
                        }.accessibilityLabel("Rendimiento de la respuesta")
                    }
                }.buttonStyle(.plain).foregroundStyle(Color.muted).padding(.leading, -12)
            }
        }
    }

    private func openShield(_ page: ShieldPage) {
        keyboard = false
        if showHistory { pendingPage = page; showHistory = false } else { shieldPage = page }
    }

    private func openSettings(_ models: Bool) {
        keyboard = false
        modelsOnly = models
        if showHistory { pendingModel = true; showHistory = false } else { showModel = true }
    }

    private var historyList: some View {
        List {
            if showHistory && session.ready { Button("Nuevo chat") { showHistory = false; session.select() } }
            if session.ready {
                Button {
                    keyboard = false
                    showHistory = false
                    session.select(Chat(temporary: !session.current.temporary))
                } label: {
                    Label(session.current.temporary ? "Cerrar chat temporal" : "Chat temporal", systemImage: "bubble.left.and.bubble.right")
                }.accessibilityIdentifier("temporaryChat")
            }
            Button { openShield(.home) } label: { Label("X7 Shield", systemImage: "shield").foregroundStyle(Color.action) }
            Button { openShield(.privacy) } label: { Label("Privacidad", systemImage: "lock") }
            Button { openSettings(true) } label: { Label("Modelos", systemImage: "cpu") }
            Button { openSettings(false) } label: { Label("Configuración", systemImage: "gearshape") }
            if session.ready { Text("Historial").font(.titleFace(16)).foregroundStyle(Color.muted) }
            if session.ready && session.chats.isEmpty { Text("Aquí aparecerán tus conversaciones.").foregroundStyle(Color.muted) }
            ForEach(session.ready ? session.chats : []) { chat in
                Button {
                    keyboard = false
                    showHistory = false
                    if chat.id != session.current.id { session.select(chat) }
                } label: {
                    VStack(alignment: .leading, spacing: 6) {
                        Text(chat.title).font(.inter(14)).foregroundStyle(Color.copy).lineLimit(1)
                        Text(chat.updated.formatted(date: .abbreviated, time: .shortened)).font(.inter(12)).foregroundStyle(Color.muted)
                    }.padding(.vertical, 6)
                }
                .listRowBackground(chat.id == session.current.id ? Color.raised : Color.clear)
                .listRowSeparator(.hidden)
                .swipeActions {
                    Button("Eliminar", role: .destructive) { removing = chat }
                }
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .disabled(session.replying || session.reading || voice.busy)
        .alert("¿Eliminar este chat?", isPresented: Binding(get: { removing != nil },
                                                             set: { if !$0 { removing = nil } }), presenting: removing) { chat in
            Button("Cancelar", role: .cancel) {}
            Button("Eliminar", role: .destructive) { session.remove(chat) }
        }
    }

    private var history: some View {
        NavigationStack {
            historyList
                .background(Color.white)
                .navigationTitle("X7 Private AI").navigationBarTitleDisplayMode(.inline)
                .toolbar { Button("Cerrar") { showHistory = false } }
        }
    }
}

struct PrimaryButton: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.font(.inter(15).weight(.semibold)).foregroundStyle(Color.white)
            .frame(maxWidth: .infinity, minHeight: 50)
            .background(Color.copy.opacity(configuration.isPressed ? 0.8 : 1), in: Capsule())
    }
}
