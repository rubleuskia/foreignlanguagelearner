import Foundation
import ZIPFoundation

/// Reads the ZIP files a person picks. The errors of ZIPFoundation carry no text of their own, and the screen showed
/// "The operation couldn’t be completed. (ZIPFoundation.Archive.ArchiveError error 13.)" in every language.
enum ArchiveReading {
    enum Failure: LocalizedError, Equatable {
        case notAnArchive
        case damaged(path: String)

        var errorDescription: String? {
            switch self {
            case .notAnArchive: AppLanguage.text("The file is not a ZIP archive.")
            case .damaged(let path): AppLanguage.format("CRC mismatch for %@.", path)
            }
        }
    }

    static func open(_ url: URL) throws -> Archive {
        do { return try Archive(url: url, accessMode: .read) }
        catch where isLibraryError(error) { throw Failure.notAnArchive }
    }

    /// Unpacks one file through `consumer`, whose own errors (a limit, a cancellation, a full disk) pass unchanged.
    static func extract(_ entry: Entry, from archive: Archive, consumer: Consumer) throws {
        let checksum: CRC32
        do { checksum = try archive.extract(entry, bufferSize: 64 * 1_024, skipCRC32: false, consumer: consumer) }
        catch where isLibraryError(error) { throw Failure.damaged(path: entry.path) }
        guard checksum == entry.checksum else { throw Failure.damaged(path: entry.path) }
    }

    /// Some of the library's error types are internal to it, so they are recognised by their module.
    private static func isLibraryError(_ error: any Error) -> Bool {
        String(reflecting: type(of: error)).contains("ZIPFoundation")
    }
}
