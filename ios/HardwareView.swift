import SwiftUI

struct TrialNotice: View {
    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Gratis y sin publicidad").font(.titleFace(16)).foregroundStyle(Color.copy)
                .accessibilityAddTraits(.isHeader)
            Text("X7 es una versión de prueba sin soporte técnico. La velocidad, la estabilidad y las funciones disponibles pueden variar según el modelo de iPhone o iPad.")
            Text("Usa la app bajo tu responsabilidad y revisa las respuestas de la IA.")
            Text("X7 es una marca registrada por Neux7z SL.").font(.inter(12)).padding(.top, 4)
            if let mail = URL(string: "mailto:contacto@neux7z.com") {
                Link("contacto@neux7z.com", destination: mail)
                    .foregroundStyle(Color.action).frame(minHeight: 44)
                    .accessibilityLabel("Contacto general por correo, contacto@neux7z.com")
            }
        }
        .font(.inter(14)).foregroundStyle(Color.muted).multilineTextAlignment(.leading)
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(16).background(Color.panel, in: RoundedRectangle(cornerRadius: 16))
    }
}

struct HardwareView: View {
    @ObservedObject var session: ChatSession
    var modelsOnly = false
    @Environment(\.dismiss) private var dismiss
    private var profile: Profile { session.profile }
    private let es = Locale(identifier: "es_ES")
    private let licenses = ["agpl", "qwen", "llama", "whisper", "whisper-cpp", "inter", "spacegrotesk", "ibmplexmono"]

    private func row(_ title: String, _ value: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 10) {
            Text(title).font(.inter(14)).foregroundStyle(Color.muted)
            Spacer()
            Text(value).font(.measure).multilineTextAlignment(.trailing)
        }
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    if !modelsOnly { TrialNotice() }
                    Label("Qwen 3.5 4B", systemImage: "cpu").font(.titleFace(21)).foregroundStyle(Color.action)
                    row("Motor activo", session.ready ? profile.engine : "Sin iniciar")
                    row("Procesador", "\(profile.cores) núcleos")
                    row("GPU", profile.graphics.isEmpty ? "Sin detectar" : profile.graphics)
                    row("Modelo", "Q4_K_M · 2,74 GB")
                    row("Fotos", Model.hasVision ? "Activadas · 672 MB" : "Opcional · Adjuntar")
                    row("Dictado", "Whisper Tiny · incluido")
                    row("Contexto", "4096 tokens")
                    Text("Pruebas del dispositivo").font(.titleFace(19))
                    ForEach(profile.trials) { trial in
                        let mark = trial.id == profile.best?.id ? "✓ " : ""
                        row(mark + trial.id, trial.valid ? String(format: "%.1f t/s · %.2f s", locale: es,
                                trial.tokensPerSecond, trial.firstMs / 1000) : "Sin validar")
                    }
                    if !profile.trials.isEmpty {
                        Text("Velocidad y primer token en dos pasadas. Se elige el menor tiempo estimado para 64 tokens.").foregroundStyle(Color.muted)
                    }
                    Text("Neural Engine").font(.titleFace(18))
                    Text(profile.neural).font(.measure)
                    Text("Core ML indica el procesador preferido para una convolución. Qwen en GGUF usa CPU o Metal.").foregroundStyle(Color.muted)
                    if #available(iOS 18.0, *), NeuralQwen.installed {
                        Text("Qwen en Core ML · Experimental").font(.titleFace(18))
                        if let test = session.neural {
                            if let reason = test.deferredReason {
                                Text(reason + (test.complete ? " Se conserva la última medición." : "")).foregroundStyle(Color.action)
                            }
                            if test.complete {
                                row("CPU y Neural Engine", String(format: "%.2f t/s", locale: es, test.speed))
                                row("Aciertos", "\(test.correct) de \(test.evaluated)")
                                row("Generación libre", test.verified ? "Correcta" : "Sin validar")
                                if let handoff = test.handoff {
                                    if let rate = handoff.gpuRate, let hits = handoff.gpuHits {
                                        row("Metal en esta prueba", String(format: "%.2f t/s", locale: es, rate))
                                        row("Aciertos de Metal", "\(hits) de 34")
                                        if let ms = handoff.gpuFirstMs, let times = test.seriesPrefixMs, times.count == 2 {
                                            row("Primer token · Core ML", String(format: "%.2f s", locale: es, times.reduce(0,+) / 2000))
                                            row("Primer token · Metal", String(format: "%.2f s", locale: es, ms / 1000))
                                        }
                                    }
                                    row("Continuación en Metal", "\(handoff.correct) de \(handoff.steps)")
                                    row("Coincidencias con Metal", "\(handoff.matches) de \(handoff.steps)")
                                } else if test.promptCorrect != nil {
                                    row("Continuación en Metal", "Sin validar")
                                }
                                if let hits = test.seriesHits, test.seriesDecodeMs?.count == 32 {
                                    row("Aciertos de Core ML", "\(hits) de 34")
                                    Text("Pesos de 4 bits. Dos pasadas de 16 pasos con el modelo preparado. La prueba de Core ML usa 128 posiciones y el chat en Metal admite 4096.").foregroundStyle(Color.muted)
                                } else {
                                    Text("Velocidad calculada con dos pasos de generación. La serie se valida por separado.").foregroundStyle(Color.muted)
                                }
                            } else {
                                Text("Prueba interrumpida. Última etapa registrada").foregroundStyle(Color.muted)
                                Text(test.status).font(.measure)
                            }
                        }
                        Text("Otra cuantización del modelo. La prueba usa datos ficticios, puede tardar varios minutos y mantiene el motor del chat.").foregroundStyle(Color.muted)
                        if session.ready && !session.replying && !Profile.limited {
                            Button("Medir Qwen en Core ML") { dismiss(); session.testNeural() }.buttonStyle(PrimaryButton())
                        } else if Profile.limited {
                            Text("Para medir de nuevo, desactiva el ahorro de batería y deja que se enfríe el dispositivo.").foregroundStyle(Color.muted)
                        }
                    }
                    if !profile.note.isEmpty { Text(profile.note).foregroundStyle(Color.action) }
                    if session.ready && !session.replying {
                        Button("Volver a medir") { dismiss(); session.prepare(repeatTest: true) }.buttonStyle(PrimaryButton())
                    }
                    Text("Privacidad").font(.titleFace(18))
                    Text("Al descargar el modelo o activar fotos, Hugging Face y su red de distribución reciben tu IP y el nombre del archivo solicitado. X7 procesa los chats, los adjuntos y el dictado en el dispositivo. El historial se cifra y se excluye de las copias de seguridad. Tu teclado tiene sus propios ajustes de privacidad.").foregroundStyle(Color.muted)
                    NavigationLink("Licencias") {
                        ScrollView {
                            VStack(alignment: .leading, spacing: 12) {
                                Text("X7 Private AI Community · AGPL-3.0-only").font(.titleFace(18))
                                Text("© 2026 Neux7z SL. Puedes usar, modificar y redistribuir el código de X7 bajo la licencia GNU AGPLv3. Se ofrece sin garantía en la medida permitida por la ley. Los modelos y componentes de terceros conservan sus licencias.")
                                if let source = URL(string: "https://github.com/SYLVARCON2049/X7-Private-AI-Community") {
                                    Link("Código fuente en GitHub", destination: source)
                                }
                                ForEach(licenses, id: \.self) { name in
                                    Text(name).font(.titleFace(18))
                                    if let url = Bundle.main.url(forResource: "\(name)-license", withExtension: "txt"),
                                       let contents = try? String(contentsOf: url, encoding: .utf8) {
                                        Text(contents).font(.inter(12))
                                    }
                                }
                            }.padding()
                        }.navigationTitle("Licencias")
                    }
                }.font(.inter(14)).padding(20)
            }
            .background(Color.white)
            .navigationTitle(modelsOnly ? "Modelos" : "Modelo local").navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Cerrar") { dismiss() } }
        }
    }
}
