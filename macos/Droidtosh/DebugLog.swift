import CryptoKit
import DroidsyncKit
import Foundation

/// Appends to ~/Library/Logs/Droidtosh/debug.log, which only this user can read.
/// The previous log is kept as debug.log.1 once the file passes `maxBytes`.
enum DebugLog {
    private static let maxBytes: UInt64 = 5 * 1024 * 1024
    private static let directory = FileManager.default
        .homeDirectoryForCurrentUser
        .appendingPathComponent("Library/Logs/Droidtosh", isDirectory: true)
    private static let url = directory.appendingPathComponent("debug.log")
    private static let rotatedURL = directory.appendingPathComponent("debug.log.1")

    static var fileURL: URL { url }
    static var rotatedFileURL: URL { rotatedURL }
    private static let queue = DispatchQueue(label: "dev.southstar21.droidtosh.debuglog")

    /// A short stand-in for an id in the log. Notification keys carry the app's own tag, often a phone
    /// number or a chat, and the log is something people share.
    static func tag(_ id: String) -> String {
        SHA256.hash(data: Data(id.utf8)).prefix(4).map { String(format: "%02x", $0) }.joined()
    }

    /// An error without its text, which can name the file.
    static func reason(_ error: Error) -> String {
        if let error = error as? FileTransferError {
            if case .compressionFailed = error { return "compressionFailed" }
            return "\(error)"
        }
        let error = error as NSError
        return "\(error.domain) \(error.code)"
    }

    static func log(_ message: String) {
        let line = "[\(Date())] \(message)\n"
        queue.async {
            let fileManager = FileManager.default
            try? fileManager.createDirectory(
                at: directory,
                withIntermediateDirectories: true,
                attributes: [.posixPermissions: 0o700]
            )
            if let size = (try? fileManager.attributesOfItem(atPath: url.path))?[.size] as? UInt64,
               size > maxBytes {
                try? fileManager.removeItem(at: rotatedURL)
                try? fileManager.moveItem(at: url, to: rotatedURL)
            }
            if !fileManager.fileExists(atPath: url.path) {
                fileManager.createFile(atPath: url.path, contents: nil, attributes: [.posixPermissions: 0o600])
            }
            guard let handle = try? FileHandle(forWritingTo: url) else { return }
            // The throwing calls: the older ones raise an exception on a full disk.
            _ = try? handle.seekToEnd()
            try? handle.write(contentsOf: Data(line.utf8))
            try? handle.close()
        }
    }
}
