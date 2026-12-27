import CryptoKit
import Foundation

struct BookDownload: Decodable, Sendable {
    let url: URL
    let bytes: Int64
    let sha256: String
}

/// Validate the destination without rewriting the path or opaque signing query.
enum S3ArtifactURL {
    private static let endpoints = [
        "s3.amazonaws.com",
        "s3.eu-north-1.amazonaws.com",
        "s3.dualstack.eu-north-1.amazonaws.com",
    ]

    static func isAllowed(_ url: URL) -> Bool {
        guard url.scheme?.lowercased() == "https", let host = url.host?.lowercased(),
              url.user == nil, url.password == nil, url.fragment == nil,
              url.port == nil || url.port == 443,
              let endpoint = endpoints.first(where: { host == $0 || host.hasSuffix("." + $0) }) else { return false }
        let path = url.path.split(separator: "/")
        if host == endpoint {
            return path.count >= 2 && validBucket(String(path[0]))
        }
        let bucket = String(host.dropLast(endpoint.count + 1))
        return !path.isEmpty && validBucket(bucket)
    }

    private static func validBucket(_ value: String) -> Bool {
        (3...63).contains(value.utf8.count)
            && value.range(of: "^[a-z0-9][a-z0-9.-]*[a-z0-9]$", options: .regularExpression) != nil
            && !value.contains("..")
            && value.range(of: "^[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+$", options: .regularExpression) == nil
    }
}

final class S3RedirectPolicy: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
                    completionHandler: @escaping @Sendable (URLRequest?) -> Void) {
        completionHandler(request.url.map(S3ArtifactURL.isAllowed) == true ? request : nil)
    }
}

protocol BookDownloadClient: Sendable {
    func download(for request: URLRequest) async throws -> (URL, HTTPURLResponse)
    /// Goes on with a transfer that broke off, from `URLError.downloadTaskResumeData`. The file holds the whole book.
    func download(resumeFrom data: Data) async throws -> (URL, HTTPURLResponse)
    /// Deletes the received part of a transfer that nobody will go on with.
    func discard(_ resumeData: Data)
}

final class URLSessionBookDownloadClient: BookDownloadClient {
    private let session: URLSession

    init() {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForResource = 3600
        config.httpShouldSetCookies = false
        config.urlCredentialStorage = nil
        session = URLSession(configuration: config, delegate: S3RedirectPolicy(), delegateQueue: nil)
    }

    deinit { session.invalidateAndCancel() }

    func download(for request: URLRequest) async throws -> (URL, HTTPURLResponse) {
        try received(await session.download(for: request))
    }

    func download(resumeFrom data: Data) async throws -> (URL, HTTPURLResponse) {
        try received(await session.download(resumeFrom: data))
    }

    func discard(_ resumeData: Data) {
        // The resume data is opaque, so only the session can find the partial file: cancelling a task deletes it.
        session.downloadTask(withResumeData: resumeData).cancel()
    }

    private func received(_ result: (URL, URLResponse)) throws -> (URL, HTTPURLResponse) {
        let (file, response) = result
        guard let response = response as? HTTPURLResponse else {
            try? FileManager.default.removeItem(at: file)
            throw BookDownloadError.downloadFailed
        }
        return (file, response)
    }
}

enum BookDownloadError: LocalizedError, Equatable {
    case invalidAddress, invalidMetadata, downloadFailed, damagedFile

    var errorDescription: String? {
        let message = switch self {
        case .invalidAddress: "Invalid artifact address."
        case .invalidMetadata: "The catalog changed. Refresh the book list."
        case .downloadFailed: "Could not download the book. Please try again."
        case .damagedFile: "The file is damaged. Download the book again."
        }
        return AppLanguage.text(message)
    }
}

actor BookDownloadService {
    static let shared = BookDownloadService()
    static let maximumBytes: Int64 = 4 * 1024 * 1024 * 1024
    private static let archivePrefix = "book-download-"
    /// The name `URLSession` gives a file while it arrives.
    private static let transferPrefix = "CFNetworkDownload_"
    /// The waits before a transfer that broke off is resumed; after the last of them the error is shown.
    static let resumeDelays: [Duration] = [.seconds(1), .seconds(2), .seconds(4), .seconds(8), .seconds(16)]
    private let client: any BookDownloadClient
    private let resumeDelays: [Duration]

    /// Removes the books that a killed app left in the temporary directory, whole or half received: the screen that asked
    /// for them is gone, and the system empties the directory at its own time. Only for the start of the process, before
    /// a download of its own can exist.
    static func removeAbandonedDownloads(in directory: URL = FileManager.default.temporaryDirectory) {
        let manager = FileManager.default
        for name in (try? manager.contentsOfDirectory(atPath: directory.path)) ?? []
        where name.hasPrefix(archivePrefix) || name.hasPrefix(transferPrefix) {
            try? manager.removeItem(at: directory.appending(path: name))
        }
    }

    init(client: any BookDownloadClient = URLSessionBookDownloadClient(), resumeDelays: [Duration] = BookDownloadService.resumeDelays) {
        self.client = client; self.resumeDelays = resumeDelays
    }

    /// `renewed` asks for a new signed link to the same book, for a transfer that outlived the first one.
    func download(_ book: BookDownload, renewed: (@Sendable () async throws -> BookDownload)? = nil) async throws -> URL {
        try Task.checkCancellation()
        try Self.validate(book)
        let temporary = try await transfer(book, renewed: renewed)
        defer { try? FileManager.default.removeItem(at: temporary) }
        try Task.checkCancellation()

        let handle = try FileHandle(forReadingFrom: temporary)
        defer { try? handle.close() }
        var hash = SHA256(), count: Int64 = 0
        while let chunk = try handle.read(upToCount: 1024 * 1024), !chunk.isEmpty {
            try Task.checkCancellation()
            count += Int64(chunk.count)
            guard count <= book.bytes else { throw BookDownloadError.damagedFile }
            hash.update(data: chunk)
        }
        let checksum = hash.finalize().map { String(format: "%02x", $0) }.joined()
        guard count == book.bytes, checksum == book.sha256.lowercased() else { throw BookDownloadError.damagedFile }
        try Task.checkCancellation()
        let destination = FileManager.default.temporaryDirectory.appending(path: "\(Self.archivePrefix)\(UUID()).zip")
        try FileManager.default.moveItem(at: temporary, to: destination)
        return destination
    }

    private static func validate(_ book: BookDownload) throws {
        guard S3ArtifactURL.isAllowed(book.url) else { throw BookDownloadError.invalidAddress }
        guard book.bytes > 0, book.bytes <= maximumBytes, book.sha256.utf8.count == 64,
              book.sha256.range(of: "^[0-9a-fA-F]{64}$", options: .regularExpression) != nil else {
            throw BookDownloadError.invalidMetadata
        }
    }

    /// Receives the file, resuming a transfer that broke off. One that broke before its first byte has nothing to resume
    /// and fails at once, so a missing connection is reported without a wait.
    private func transfer(_ book: BookDownload, renewed: (@Sendable () async throws -> BookDownload)?) async throws -> URL {
        var url = book.url, resumeData: Data?, breaks = 0, renewal = renewed
        defer { if let resumeData { client.discard(resumeData) } }
        while true {
            let file: URL, response: HTTPURLResponse
            do {
                (file, response) = if let resumeData {
                    try await client.download(resumeFrom: resumeData)
                } else {
                    try await client.download(for: URLRequest(url: url))
                }
            } catch let error as URLError where Self.isBreak(error) {
                // A failed attempt to resume may bring no data of its own: the data it was given still holds.
                resumeData = error.downloadTaskResumeData ?? resumeData
                guard resumeData != nil, breaks < resumeDelays.count else { throw error }
                try await Task.sleep(for: resumeDelays[breaks])
                breaks += 1
                continue
            }
            let resumed = resumeData != nil
            resumeData = nil // The client has taken over the partial file.
            guard let finalURL = response.url, S3ArtifactURL.isAllowed(finalURL) else {
                try? FileManager.default.removeItem(at: file)
                throw BookDownloadError.invalidAddress
            }
            // 200 also answers a resumed request, when S3 sends the whole file again.
            if response.statusCode == 200 || resumed && response.statusCode == 206 { return file }
            try? FileManager.default.removeItem(at: file)
            // S3 answers 403 to a link that expired. Resume data belongs to its link, so the file starts over.
            guard response.statusCode == 403, resumed, let renew = renewal else { throw BookDownloadError.downloadFailed }
            renewal = nil
            let link = try await renew()
            try Self.validate(link)
            guard link.bytes == book.bytes, link.sha256.lowercased() == book.sha256.lowercased() else {
                throw BookDownloadError.invalidMetadata
            }
            url = link.url
        }
    }

    private static func isBreak(_ error: URLError) -> Bool {
        switch error.code {
        case .timedOut, .networkConnectionLost, .notConnectedToInternet, .cannotConnectToHost, .cannotFindHost, .dnsLookupFailed: true
        default: false
        }
    }
}
