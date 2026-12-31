import CryptoKit
import Foundation
import Security

enum LocalStore {
    static let folder = URL.applicationSupportDirectory.appendingPathComponent("X7PrivateAI", isDirectory: true)
    private static let chats = folder.appendingPathComponent("chats.bin")

    static func prepare() throws {
        var url = folder
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try url.setResourceValues(values)
    }

    private static func key(create: Bool) throws -> SymmetricKey {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: Bundle.main.bundleIdentifier ?? "com.x7.privateai",
            kSecAttrAccount as String: "device-history"
        ]
        var search = query
        search[kSecReturnData as String] = true
        var item: CFTypeRef?
        let status = SecItemCopyMatching(search as CFDictionary, &item)
        if status == errSecSuccess, let bytes = item as? Data, bytes.count == 32 {
            return SymmetricKey(data: bytes)
        }
        guard status == errSecItemNotFound, create else { throw CocoaError(.fileReadNoPermission) }
        let secret = SymmetricKey(size: .bits256)
        var entry = query
        entry[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        entry[kSecValueData as String] = secret.withUnsafeBytes { Data($0) }
        guard SecItemAdd(entry as CFDictionary, nil) == errSecSuccess else {
            throw CocoaError(.fileWriteNoPermission)
        }
        return secret
    }

    static func load() throws -> [Chat] {
        try prepare()
        guard FileManager.default.fileExists(atPath: chats.path) else { return [] }
        let sealed = try AES.GCM.SealedBox(combined: Data(contentsOf: chats))
        let data = try AES.GCM.open(sealed, using: key(create: false))
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        return try decoder.decode([Chat].self, from: data)
    }

    static func save(_ value: [Chat]) throws {
        guard !value.contains(where: { $0.temporary }) else { throw CocoaError(.fileWriteNoPermission) }
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        let key = try key(create: !FileManager.default.fileExists(atPath: chats.path))
        let sealed = try AES.GCM.seal(encoder.encode(value), using: key)
        guard let data = sealed.combined else { throw CocoaError(.fileWriteUnknown) }
        try data.write(to: chats, options: [.atomic, .completeFileProtection])
    }
}
