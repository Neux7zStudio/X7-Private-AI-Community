import Foundation
import Vision
import CoreML

struct ShieldRules: Decodable {
    struct Signal: Decodable {
        let pattern: String
        let label: String
        let weight: Int
    }
    struct Incident: Decodable {
        let title: String
        let steps: [String]
    }
    let link: String
    let shorteners: [String]
    let signals: [Signal]
    let moneyMention: Signal
    let warning, contactChange, moneyRequest, family, familyPayment: String
    let phoneProblem, requestMoneyLabel, impersonation, verifyFamily: String
    let incidents: [Incident]
    let prompt: String
    let unsafeClaims: String
    let discarded: String

    func opinion(_ value: String) -> String {
        let plain = value.replacingOccurrences(of: "**", with: "").replacingOccurrences(of: "`", with: " ")
        let words = plain.lowercased().folding(options: .diacriticInsensitive, locale: Locale(identifier: "es_ES"))
            .replacingOccurrences(of: "\\s+", with: " ", options: .regularExpression)
        return words.range(of: unsafeClaims, options: .regularExpression) == nil ? plain : discarded
    }

    static let shared: ShieldRules? = {
        guard let url = Bundle.main.url(forResource: "shield", withExtension: "json"),
              let data = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(ShieldRules.self, from: data)
    }()

    func analyze(_ value: String, linkOnly: Bool = false) throws -> ShieldResult {
        guard !value.isEmpty, value.utf16.count <= 12000 else { throw LocalError.attachment }
        var result = ShieldResult()
        let invisible = "[\u{200B}-\u{200F}\u{202A}-\u{202E}\u{2060}-\u{2069}\u{FEFF}]"
        if value.range(of: invisible, options: .regularExpression) != nil {
            result.flag(1, "Contiene caracteres invisibles o de dirección de texto.")
        }
        let text = value.replacingOccurrences(of: invisible, with: "", options: .regularExpression)
            .lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
        let words = text.folding(options: .diacriticInsensitive, locale: Locale(identifier: "es_ES"))
        let message = words.replacingOccurrences(of: "\\s+", with: " ", options: .regularExpression)
        let requests = message.replacingOccurrences(of: warning, with: " . ", options: .regularExpression)
        for rule in signals where requests.range(of: rule.pattern, options: .regularExpression) != nil {
            result.flag(rule.weight, rule.label)
        }
        let phone = message.range(of: contactChange, options: .regularExpression) != nil
        let payment = message.range(of: moneyRequest, options: .regularExpression) != nil
        if payment && message.range(of: family, options: .regularExpression) != nil &&
            (phone || message.range(of: familyPayment, options: .regularExpression) != nil) {
            result.flag(3, impersonation)
            result.targetedAdvice = verifyFamily
        } else {
            if phone { result.flag(1, phoneProblem) }
            if payment { result.flag(1, requestMoneyLabel) }
            else if message.range(of: moneyMention.pattern, options: .regularExpression) != nil {
                result.flag(moneyMention.weight, moneyMention.label)
            }
        }
        let detector = try NSRegularExpression(pattern: link)
        let matches = detector.matches(in: text, range: NSRange(text.startIndex..., in: text))
        if linkOnly && (matches.count != 1 || matches.first?.range.length != text.utf16.count) {
            result.flag(1, "No se reconoce un único enlace web completo. Revisa lo que has pegado.")
        }
        if matches.count > 32 { result.flag(1, "Lectura parcial. Solo se han revisado los primeros 32 enlaces.") }
        for match in matches.prefix(32) {
            guard let range = Range(match.range, in: text) else { continue }
            let url = String(text[range]).trimmingCharacters(in: CharacterSet(charactersIn: ".,;!)}"))
            if url.hasPrefix("http://") { result.flag(1, "El enlace usa HTTP sin cifrado.") }
            let raw = url.dropFirst(url.hasPrefix("https://") ? 8 : url.hasPrefix("http://") ? 7 : 0)
            let authority = raw.prefix { !"/?#".contains($0) }
            if authority.contains("@") { result.flag(3, "El enlace contiene un usuario antes de @ que puede ocultar el destino.") }
            let hostPort = String(authority.split(separator: "@", omittingEmptySubsequences: false).last ?? "")
            let parts = hostPort.components(separatedBy: ":")
            var host = parts[0]
            while host.last == "." { host.removeLast() }
            if hostPort.hasPrefix("[") || host.range(of: "^[0-9.]+$", options: .regularExpression) != nil {
                result.flag(2, "Usa una dirección numérica en lugar de un dominio reconocible.")
                continue
            }
            let labels = host.components(separatedBy: ".")
            if !host.utf8.allSatisfy({ $0 < 128 }) || labels.contains(where: { $0.hasPrefix("xn--") }) {
                result.flag(1, "Dominio internacionalizado. Comprueba que las letras no imiten otro nombre.")
            }
            guard (3...253).contains(host.utf8.count), labels.count > 1, labels.allSatisfy({
                (1...63).contains($0.count) && !$0.hasPrefix("-") && !$0.hasSuffix("-") &&
                $0.range(of: "^[a-z0-9-]+$", options: .regularExpression) != nil
            }), !url.contains("\\"), parts.count == 1 || (parts.count == 2 && (1...65535).contains(Int(parts[1]) ?? 0)) else {
                result.flag(1, "Hay un destino ambiguo. Comprueba la dirección en la app oficial.")
                continue
            }
            if !result.domains.contains(host) { result.domains.append(host) }
            if shorteners.contains(where: { host == $0 || host.hasSuffix("." + $0) }) {
                result.flag(1, "Un enlace acortado oculta el destino final.")
            }
        }
        if !matches.isEmpty && result.score > 0 { result.score += 1 }
        return result
    }

    func inspect(_ item: Attachment, linkOnly: Bool) throws -> ShieldResult {
        guard let image = item.photo else { return try analyze(item.text, linkOnly: linkOnly) }
        var qr = VNDetectBarcodesRequest()
        qr.symbologies = [.qr]
        var incomplete = false
        do {
            try VNImageRequestHandler(cgImage: image).perform([qr])
        } catch {
            if VNDetectBarcodesRequest.supportedRevisions.contains(VNDetectBarcodesRequestRevision2) {
                qr = VNDetectBarcodesRequest()
                qr.revision = VNDetectBarcodesRequestRevision2
                qr.symbologies = [.qr]
                do {
                    for (stage, devices) in try qr.supportedComputeStageDevices {
                        for device in devices {
                            if case .cpu = device { qr.setComputeDevice(device, for: stage); break }
                        }
                    }
                    try VNImageRequestHandler(cgImage: image).perform([qr])
                } catch { incomplete = true }
            } else { incomplete = true }
        }
        let codes = (qr.results ?? []).compactMap(\.payloadStringValue)
        var read = VNRecognizeTextRequest()
        read.automaticallyDetectsLanguage = true
        read.recognitionLevel = .accurate
        do { try VNImageRequestHandler(cgImage: image).perform([read]) }
        catch {
            read = VNRecognizeTextRequest()
            read.recognitionLevel = .fast
            do { try VNImageRequestHandler(cgImage: image).perform([read]) }
            catch { incomplete = true }
        }
        let lines = (read.results ?? []).compactMap { $0.topCandidates(1).first?.string }
        let combined = (codes + lines).joined(separator: "\n")
        var result = combined.isEmpty ? ShieldResult() : try analyze(String(combined.unicodeScalars.prefix(6000)))
        result.unreadable = combined.isEmpty
        result.partial = incomplete || combined.unicodeScalars.count > 6000
        result.qrCount = codes.count
        result.recognized = String(lines.joined(separator: "\n").prefix(6000))
        return result
    }
}

struct ShieldResult {
    var domains = [String]()
    var reasons = [String]()
    var score = 0
    var targetedAdvice: String?
    var unreadable = false
    var partial = false
    var qrCount = 0
    var recognized = ""
    var high: Bool { score >= 3 }
    var title: String {
        if unreadable { return "No se ha podido leer texto ni un QR" }
        return high ? "Riesgo alto" : reasons.isEmpty ? "Sin señales claras" : "Conviene revisarlo"
    }
    var advice: String {
        if let targetedAdvice { return targetedAdvice }
        if unreadable { return "Prueba con una captura más nítida o pega el texto." }
        if high { return "Evita responder o abrir enlaces. Contacta con la entidad desde su app oficial o por un canal conocido." }
        if !reasons.isEmpty { return "Verifica el remitente por otra vía antes de actuar. Evita compartir claves o datos de pago." }
        return "Esto no garantiza que sea seguro. Comprueba el origen antes de continuar."
    }
    mutating func flag(_ weight: Int, _ reason: String) {
        if !reasons.contains(reason) { reasons.append(reason); score += weight }
    }
}

struct PrivacyReport {
    var accesses = [String: Int]()
    var domains = [String: Int]()
    var flagged = Set<String>()
    var skipped = 0

    static func read(_ url: URL) throws -> PrivacyReport {
        guard url.isFileURL else { throw LocalError.attachment }
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let limit = 16 * 1024 * 1024
        let info = try url.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey, .isUbiquitousItemKey])
        guard info.isRegularFile == true, info.isUbiquitousItem != true, (1...limit).contains(info.fileSize ?? 0) else {
            throw LocalError.attachment
        }
        let input = try FileHandle(forReadingFrom: url)
        defer { try? input.close() }
        guard let data = try input.read(upToCount: limit + 1), data.count <= limit else { throw LocalError.attachment }
        return try parse(data)
    }

    static func parse(_ data: Data) throws -> PrivacyReport {
        var report = PrivacyReport()
        let names = ["camera": "Cámara", "microphone": "Micrófono", "location": "Ubicación", "photos": "Fotos",
                     "contacts": "Contactos", "screenRecording": "Pantalla", "mediaLibrary": "Biblioteca"]
        func validName(_ s: String) -> Bool {
            !s.isEmpty && s.utf8.count <= 253 && s.utf8.allSatisfy {
                (48...57).contains($0) || (65...90).contains($0) || (97...122).contains($0) || [45,46,95].contains($0)
            }
        }
        var seen = Set<String>()
        for line in data.split(separator: 10, maxSplits: 60000) {
            guard !Task.isCancelled else { throw CancellationError() }
            guard line.count < 65536,
                  let row = try? JSONSerialization.jsonObject(with: Data(line)) as? [String: Any] else {
                report.skipped += 1
                continue
            }
            switch row["type"] as? String {
            case "access":
                if row["kind"] as? String == "intervalEnd" { continue }
                guard row["kind"] as? String == "intervalBegin",
                      let category = row["category"] as? String, let name = names[category],
                      let accessor = row["accessor"] as? [String: Any],
                      let app = (accessor["identifier"] ?? accessor["bundleID"]) as? String, validName(app) else {
                    report.skipped += 1; continue
                }
                if let id = row["identifier"] as? String, !id.isEmpty,
                   !seen.insert(app + "|" + category + "|" + id).inserted { continue }
                report.accesses[name + " · " + app, default: 0] += 1
            case "networkActivity":
                guard let domain = row["domain"] as? String, validName(domain),
                      let app = row["bundleID"] as? String, validName(app),
                      let hits = row["hits"] as? Int, (1...1_000_000_000).contains(hits) else {
                    report.skipped += 1; continue
                }
                let key = domain.lowercased() + " · " + app
                report.domains[key, default: 0] += hits
                if row["domainType"] as? Int == 1 { report.flagged.insert(key) }
            default: report.skipped += 1
            }
        }
        guard !report.accesses.isEmpty || !report.domains.isEmpty else { throw LocalError.attachment }
        return report
    }
}
