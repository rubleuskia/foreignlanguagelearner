import CryptoKit
import ImageIO
import UIKit

/// Covers of the catalog by their address. The site forbids HTTP caching, so they are kept here: decoded in memory, and as files
/// in the caches directory. `AsyncImage` did not ask again for a cover whose request was cancelled by scrolling.
actor CatalogCoverLoader {
    static let shared = CatalogCoverLoader()

    private let directory: URL
    private let fetch: @Sendable (URL) async throws -> Data
    private let pause: Duration
    private let images = NSCache<NSURL, UIImage>()

    init(directory: URL = URL.cachesDirectory.appending(path: "CatalogCovers", directoryHint: .isDirectory), pause: Duration = .seconds(1),
         fetch: @escaping @Sendable (URL) async throws -> Data = CatalogCoverLoader.download) {
        self.directory = directory; self.pause = pause; self.fetch = fetch
        images.totalCostLimit = 48 * 1_024 * 1_024
    }

    /// Only the site of the catalog is asked for pictures.
    static func isCover(_ url: URL) -> Bool { url.scheme == "https" && url.host == "wolnelektury.pl" }

    private static let session: URLSession = {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 20
        return URLSession(configuration: configuration)
    }()
    static let download: @Sendable (URL) async throws -> Data = { url in
        let (data, response) = try await session.data(from: url)
        guard (response as? HTTPURLResponse)?.statusCode == 200, data.count <= BookCoverService.maximumBytes else { throw URLError(.badServerResponse) }
        return data
    }

    /// The picture, or `nil` after three failed attempts. A cancelled request leaves nothing behind: the next one starts anew.
    func image(_ url: URL) async -> UIImage? {
        if let image = images.object(forKey: url as NSURL) { return image }
        guard let data = await data(url), let image = Self.decode(data) else { return nil }
        images.setObject(image, forKey: url as NSURL, cost: Int(image.size.width * image.size.height * 4))
        return image
    }

    func data(_ url: URL) async -> Data? {
        guard Self.isCover(url) else { return nil }
        let file = directory.appending(path: SHA256.hash(data: Data(url.absoluteString.utf8)).map { String(format: "%02x", $0) }.joined())
        if let data = try? Data(contentsOf: file) { return data }
        for attempt in 1...3 {
            if let data = try? await fetch(url), Self.decode(data) != nil {
                try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
                try? data.write(to: file, options: .atomic)
                return data
            }
            guard !Task.isCancelled, attempt < 3 else { return nil }
            guard (try? await Task.sleep(for: pause * attempt)) != nil else { return nil }
        }
        return nil
    }

    private static func decode(_ data: Data) -> UIImage? {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceThumbnailMaxPixelSize: 720,
                kCGImageSourceShouldCacheImmediately: true
              ] as CFDictionary) else { return nil }
        return UIImage(cgImage: image)
    }
}
