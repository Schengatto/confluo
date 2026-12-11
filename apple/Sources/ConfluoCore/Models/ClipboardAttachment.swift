import Foundation

/// Pure helpers for media files and images pasted from the system clipboard.
public enum ClipboardAttachment {
    public static func generatedImageFilename(date: Date = Date()) -> String {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyyMMdd-HHmmss"
        return "immagine-\(formatter.string(from: date)).png"
    }

    public static func inferMediaInfo(filename: String) -> (mimeType: String, kind: MessageKind) {
        let lower = filename.lowercased()
        if lower.hasSuffix(".png") { return ("image/png", .image) }
        if lower.hasSuffix(".jpg") || lower.hasSuffix(".jpeg") { return ("image/jpeg", .image) }
        if lower.hasSuffix(".webp") { return ("image/webp", .image) }
        if lower.hasSuffix(".gif") { return ("image/gif", .image) }
        if lower.hasSuffix(".heic") || lower.hasSuffix(".heif") { return ("image/heic", .image) }
        if lower.hasSuffix(".bmp") { return ("image/bmp", .image) }
        if lower.hasSuffix(".mp4") || lower.hasSuffix(".m4v") { return ("video/mp4", .video) }
        if lower.hasSuffix(".mov") { return ("video/quicktime", .video) }
        if lower.hasSuffix(".webm") { return ("video/webm", .video) }
        if lower.hasSuffix(".mkv") { return ("video/x-matroska", .video) }
        if lower.hasSuffix(".avi") { return ("video/x-msvideo", .video) }
        if lower.hasSuffix(".mp3") { return ("audio/mpeg", .audio) }
        if lower.hasSuffix(".m4a") { return ("audio/mp4", .audio) }
        if lower.hasSuffix(".wav") { return ("audio/wav", .audio) }
        if lower.hasSuffix(".ogg") || lower.hasSuffix(".opus") { return ("audio/ogg", .audio) }
        if lower.hasSuffix(".pdf") { return ("application/pdf", .file) }
        if lower.hasSuffix(".zip") { return ("application/zip", .file) }
        return ("application/octet-stream", .file)
    }
}
