import Foundation
import CoreTransferable
import ImageIO
import PDFKit
import UniformTypeIdentifiers
import UIKit

struct Attachment {
    let name: String
    var text = ""
    var photo: CGImage?
    var partial = false
    var transcript = false
    var question: String { photo == nil ? "Resume el texto adjunto." : "Describe esta imagen." }
    var detail: String {
        if photo != nil { return partial ? "Imagen · solo la primera página" : "Imagen · en el dispositivo" }
        return "\(text.count) caracteres" + (partial ? " · lectura parcial" : " · texto")
    }

    static func document(_ name: String, _ value: String, partial: Bool = false) throws -> Attachment {
        let slice = value.unicodeScalars.prefix(6001)
        let text = String(slice.prefix(6000)).trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, !text.contains("\0"), !text.contains("\u{fffd}") else { throw LocalError.attachment }
        return Attachment(name: name, text: text, partial: partial || slice.count > 6000)
    }

    static func read(_ url: URL, photo: Bool = false) throws -> Attachment {
        guard url.isFileURL else { throw LocalError.attachment }
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let meta = try url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey, .isUbiquitousItemKey])
        let limit = 16 * 1024 * 1024
        guard meta.isRegularFile == true, meta.isUbiquitousItem != true, let size = meta.fileSize,
              (1...limit).contains(size) else { throw LocalError.attachment }
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        guard let data = try handle.read(upToCount: limit + 1), data.count == size else { throw LocalError.attachment }
        let name = photo ? "Foto" : String(url.lastPathComponent.unicodeScalars.filter {
            !CharacterSet.controlCharacters.contains($0)
        }.prefix(100).map(Character.init))
        let ext = url.pathExtension.lowercased()
        if !photo && ext == "pdf" {
            guard let doc = PDFDocument(data: data), !doc.isLocked, doc.pageCount > 0 else { throw LocalError.attachment }
            var value = ""
            var pages = 0
            var missed = false
            while pages < min(12, doc.pageCount), value.unicodeScalars.count <= 6000 {
                let content = doc.page(at: pages)?.string ?? ""
                if content.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { missed = true }
                else { value += String(content.unicodeScalars.prefix(6001)) + "\n" }
                pages += 1
            }
            if !value.isEmpty { return try document(name, value, partial: missed || pages < doc.pageCount) }
            guard let page = doc.page(at: 0), let pageImage = page.thumbnail(of: CGSize(width: 768, height: 768),
                                                                            for: .cropBox).cgImage,
                  let jpeg = UIImage(cgImage: pageImage).jpegData(compressionQuality: 0.94) else {
                throw LocalError.attachment
            }
            return Attachment(name: name, photo: try thumbnail(jpeg), partial: true)
        }
        if !photo && ["txt","md","log","csv","json","tsv"].contains(ext) {
            let text = String(decoding: data.prefix(24008), as: UTF8.self)
            return try document(name, text.hasPrefix("\u{feff}") ? String(text.dropFirst()) : text)
        }
        return Attachment(name: name, photo: try thumbnail(data))
    }

    private static func thumbnail(_ data: Data) throws -> CGImage {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let w = properties[kCGImagePropertyPixelWidth] as? Int,
              let h = properties[kCGImagePropertyPixelHeight] as? Int, w > 0, h > 0,
              w <= 80_000_000 / h, max(w, h) <= 64 * min(w, h) else { throw LocalError.attachment }
        let options: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true,
                                       kCGImageSourceCreateThumbnailWithTransform: true,
                                       kCGImageSourceThumbnailMaxPixelSize: 768,
                                       kCGImageSourceShouldCacheImmediately: true]
        guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else {
            throw LocalError.attachment
        }
        return image
    }

    static func rgb(_ image: CGImage) -> [UInt8]? {
        let w = image.width, h = image.height
        guard w > 0, h > 0, w <= 768, h <= 768, let context = CGContext(
            data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4,
            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue),
            let base = context.data?.assumingMemoryBound(to: UInt8.self) else { return nil }
        let rect = CGRect(x: 0, y: 0, width: w, height: h)
        context.setFillColor(gray: 1, alpha: 1)
        context.fill(rect)
        context.draw(image, in: rect)
        return withExtendedLifetime(context) {
            var bytes = [UInt8](repeating: 0, count: w * h * 3)
            for i in 0..<(w * h) {
                bytes[i * 3] = base[i * 4]
                bytes[i * 3 + 1] = base[i * 4 + 1]
                bytes[i * 3 + 2] = base[i * 4 + 2]
            }
            return bytes
        }
    }
}

struct PhotoInput: Transferable {
    let item: Attachment
    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .image) { file in
            PhotoInput(item: try Attachment.read(file.file, photo: true))
        }
    }
}
