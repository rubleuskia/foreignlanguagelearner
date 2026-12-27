import CryptoKit
import Foundation
import Network
import Synchronization
import XCTest
@testable import ForeignLanguageLearner

final class BookDownloadTests: XCTestCase {
    private let url = URL(string: "https://test-library.s3.amazonaws.com/library/book.zip?versionId=version&X-Amz-Signature=a%2Fb%2Bc%3D")!

    func testS3VirtualHostedAndPathStyleEndpoints() {
        for endpoint in ["s3.amazonaws.com", "s3.eu-north-1.amazonaws.com", "s3.dualstack.eu-north-1.amazonaws.com"] {
            for address in ["https://test-library.\(endpoint)/library/book.zip",
                            "https://\(endpoint)/test-library/library/book.zip"] {
                XCTAssertTrue(S3ArtifactURL.isAllowed(URL(string: address)!), address)
            }
        }
        XCTAssertTrue(S3ArtifactURL.isAllowed(URL(string: "https://test-library.s3.amazonaws.com:443/book.zip")!))
        XCTAssertTrue(S3ArtifactURL.isAllowed(URL(string: "https://test.library.s3.eu-north-1.amazonaws.com/book.zip")!))
    }

    func testRejectsUntrustedHostsCredentialsAndMalformedDestinations() {
        for address in [
            "http://test-library.s3.amazonaws.com/book.zip",
            "https://test-library.s3.amazonaws.com.evil.test/book.zip",
            "https://s3.amazonaws.com.evil.test/test-library/book.zip",
            "https://evil.test/book.zip", "https://ec2.eu-north-1.amazonaws.com/book.zip",
            "https://test-library.s3.eu-west-1.amazonaws.com/book.zip",
            "https://user@test-library.s3.amazonaws.com/book.zip",
            "https://user:password@test-library.s3.amazonaws.com/book.zip",
            "https://test-library.s3.amazonaws.com:8443/book.zip",
            "https://test-library.s3.amazonaws.com/book.zip#fragment",
            "https://test-library.s3.amazonaws.com/", "https://s3.amazonaws.com/test-library",
            "https://a.s3.amazonaws.com/book.zip", "https://test..library.s3.amazonaws.com/book.zip",
            "https://192.168.1.1.s3.amazonaws.com/book.zip", "file:///tmp/book.zip",
        ] {
            XCTAssertFalse(S3ArtifactURL.isAllowed(URL(string: address)!), address)
        }
    }

    func testRedirectPolicyPreservesSignedRequestAndRejectsOtherHosts() async {
        let session = URLSession(configuration: .ephemeral)
        defer { session.invalidateAndCancel() }
        let task = session.dataTask(with: url)
        defer { task.cancel() }
        let response = HTTPURLResponse(url: url, statusCode: 307, httpVersion: nil, headerFields: nil)!
        let policy = S3RedirectPolicy()
        for destination in [url, URL(string: "https://evil.test/book.zip")!] {
            let request = URLRequest(url: destination)
            let result: URLRequest? = await withCheckedContinuation { continuation in
                policy.urlSession(session, task: task, willPerformHTTPRedirection: response, newRequest: request) {
                    continuation.resume(returning: $0)
                }
            }
            XCTAssertEqual(result?.url, destination == url ? url : nil)
        }
    }

    func testGlobalSignedURLDownloadsWithoutRewritingAndChecksIntegrity() async throws {
        let fixture = try Fixture(url: url)
        defer { fixture.remove() }
        let client = StubClient(file: fixture.file, response: fixture.response)
        let service = BookDownloadService(client: client)
        let descriptor = BookDownload(url: url, bytes: fixture.book.bytes, sha256: fixture.book.sha256.uppercased())
        let downloaded = try await service.download(descriptor)
        defer { try? FileManager.default.removeItem(at: downloaded) }
        XCTAssertEqual(try Data(contentsOf: downloaded), fixture.data)
        XCTAssertEqual(downloaded.pathExtension, "zip")
        XCTAssertFalse(FileManager.default.fileExists(atPath: fixture.file.path))
        let requests = await client.captured()
        XCTAssertEqual(requests.count, 1)
        XCTAssertEqual(requests[0].url?.absoluteString, url.absoluteString)
        XCTAssertNil(requests[0].value(forHTTPHeaderField: "Authorization"))
    }

    func testInvalidMetadataIsRejectedBeforeNetwork() async throws {
        let fixture = try Fixture(url: url)
        defer { fixture.remove() }
        let client = StubClient(file: fixture.file, response: fixture.response)
        let service = BookDownloadService(client: client)
        for descriptor in [
            BookDownload(url: url, bytes: 0, sha256: fixture.book.sha256),
            BookDownload(url: url, bytes: BookDownloadService.maximumBytes + 1, sha256: fixture.book.sha256),
            BookDownload(url: url, bytes: 1, sha256: "bad"),
            BookDownload(url: url, bytes: 1, sha256: String(repeating: "x", count: 64)),
            BookDownload(url: url, bytes: 1, sha256: String(repeating: "a", count: 64) + "\n"),
        ] {
            do { _ = try await service.download(descriptor); XCTFail("Invalid metadata accepted") }
            catch { XCTAssertEqual(error as? BookDownloadError, .invalidMetadata) }
        }
        let requests = await client.captured()
        XCTAssertTrue(requests.isEmpty)
        XCTAssertTrue(FileManager.default.fileExists(atPath: fixture.file.path))
    }

    func testUntrustedInitialURLIsRejectedBeforeNetwork() async throws {
        let fixture = try Fixture(url: url)
        defer { fixture.remove() }
        let client = StubClient(file: fixture.file, response: fixture.response)
        let service = BookDownloadService(client: client)
        do {
            _ = try await service.download(BookDownload(url: URL(string: "https://evil.test/book.zip")!,
                bytes: fixture.book.bytes, sha256: fixture.book.sha256))
            XCTFail("Untrusted URL accepted")
        } catch { XCTAssertEqual(error as? BookDownloadError, .invalidAddress) }
        let requests = await client.captured()
        XCTAssertTrue(requests.isEmpty)
    }

    func testWrongSizeAndChecksumRemoveDownloadedTemporaryFile() async throws {
        for variant in 0..<3 {
            let fixture = try Fixture(url: url)
            defer { fixture.remove() }
            let client = StubClient(file: fixture.file, response: fixture.response)
            let descriptor = BookDownload(url: url,
                bytes: fixture.book.bytes + (variant == 0 ? -1 : variant == 1 ? 1 : 0),
                sha256: variant == 2 ? String(repeating: "0", count: 64) : fixture.book.sha256)
            do { _ = try await BookDownloadService(client: client).download(descriptor); XCTFail("Damaged file accepted") }
            catch { XCTAssertEqual(error as? BookDownloadError, .damagedFile) }
            XCTAssertFalse(FileManager.default.fileExists(atPath: fixture.file.path))
        }
    }

    func testFailedResponseAndUnsafeFinalURLRemoveDownloadedTemporaryFile() async throws {
        for unsafe in [false, true] {
            let fixture = try Fixture(url: url)
            defer { fixture.remove() }
            let response = HTTPURLResponse(url: unsafe ? URL(string: "https://evil.test/book.zip")! : url,
                statusCode: unsafe ? 200 : 403, httpVersion: nil, headerFields: nil)!
            let client = StubClient(file: fixture.file, response: response)
            do { _ = try await BookDownloadService(client: client).download(fixture.book); XCTFail("Bad response accepted") }
            catch { XCTAssertEqual(error as? BookDownloadError, unsafe ? .invalidAddress : .downloadFailed) }
            XCTAssertFalse(FileManager.default.fileExists(atPath: fixture.file.path))
        }
    }

    func testCancellationAfterTransferRemovesDownloadedTemporaryFile() async throws {
        let fixture = try Fixture(url: url)
        defer { fixture.remove() }
        let client = PausedClient(file: fixture.file, response: fixture.response)
        let service = BookDownloadService(client: client)
        let download = Task { try await service.download(fixture.book) }
        await client.waitUntilStarted()
        download.cancel()
        await client.finish()
        do { _ = try await download.value; XCTFail("Cancelled download succeeded") }
        catch { XCTAssertTrue(error is CancellationError) }
        XCTAssertFalse(FileManager.default.fileExists(atPath: fixture.file.path))
    }

    func testABrokenTransferIsResumed() async throws {
        let fixture = try Fixture(url: url)
        defer { fixture.remove() }
        // The second attempt breaks before it receives anything, so it brings no resume data of its own.
        let client = ScriptedClient([.failure(Self.lost("first")), .failure(URLError(.notConnectedToInternet)),
                                     .failure(Self.lost("second")), .success((fixture.file, fixture.response(206)))])
        let downloaded = try await BookDownloadService(client: client, resumeDelays: Self.noDelays).download(fixture.book)
        defer { try? FileManager.default.removeItem(at: downloaded) }
        XCTAssertEqual(try Data(contentsOf: downloaded), fixture.data)
        XCTAssertEqual(client.calls, [.start(url), .resume("first"), .resume("first"), .resume("second")])
        XCTAssertEqual(client.discarded, [])
    }

    func testAResumedBookIsStillVerified() async throws {
        for (address, sha256, expected) in [(url, String(repeating: "0", count: 64), BookDownloadError.damagedFile),
                                            (URL(string: "https://evil.test/book.zip")!, nil, .invalidAddress)] {
            let fixture = try Fixture(url: url)
            defer { fixture.remove() }
            let response = HTTPURLResponse(url: address, statusCode: 206, httpVersion: nil, headerFields: nil)!
            let client = ScriptedClient([.failure(Self.lost("part")), .success((fixture.file, response))])
            let book = BookDownload(url: url, bytes: fixture.book.bytes, sha256: sha256 ?? fixture.book.sha256)
            do {
                _ = try await BookDownloadService(client: client, resumeDelays: Self.noDelays).download(book)
                XCTFail("A bad book accepted")
            } catch { XCTAssertEqual(error as? BookDownloadError, expected) }
            XCTAssertFalse(FileManager.default.fileExists(atPath: fixture.file.path))
        }
    }

    func testAPartialAnswerToAWholeRequestIsRefused() async throws {
        let fixture = try Fixture(url: url)
        defer { fixture.remove() }
        let client = ScriptedClient([.success((fixture.file, fixture.response(206)))])
        do { _ = try await BookDownloadService(client: client).download(fixture.book); XCTFail("Partial answer accepted") }
        catch { XCTAssertEqual(error as? BookDownloadError, .downloadFailed) }
    }

    func testTheErrorIsShownWhenTheAttemptsRunOut() async throws {
        let fixture = try Fixture(url: url)
        defer { fixture.remove() }
        let client = ScriptedClient((0...2).map { .failure(Self.lost("part \($0)", code: .timedOut)) })
        do {
            _ = try await BookDownloadService(client: client, resumeDelays: [.zero, .zero]).download(fixture.book)
            XCTFail("A broken download succeeded")
        } catch { XCTAssertEqual((error as? URLError)?.code, .timedOut) }
        XCTAssertEqual(client.calls, [.start(url), .resume("part 0"), .resume("part 1")])
        XCTAssertEqual(client.discarded, ["part 2"])
    }

    func testOnlyABreakOfTheConnectionWithReceivedBytesIsRetried() async throws {
        let fixture = try Fixture(url: url)
        defer { fixture.remove() }
        for failure in [URLError(.notConnectedToInternet), Self.lost("part", code: .cancelled), Self.lost("part", code: .cannotWriteToFile)] {
            let client = ScriptedClient([.failure(failure)])
            do {
                _ = try await BookDownloadService(client: client, resumeDelays: Self.noDelays).download(fixture.book)
                XCTFail("A failed download succeeded")
            } catch { XCTAssertEqual((error as? URLError)?.code, failure.code) }
            XCTAssertEqual(client.calls, [.start(url)])
        }
    }

    func testCancellationStopsTheWaitBeforeTheNextAttempt() async throws {
        let fixture = try Fixture(url: url)
        defer { fixture.remove() }
        let client = ScriptedClient([.failure(Self.lost("part"))])
        let service = BookDownloadService(client: client, resumeDelays: [.seconds(600)])
        let download = Task { try await service.download(fixture.book) }
        while client.calls.isEmpty { try await Task.sleep(for: .milliseconds(5)) }
        try await Task.sleep(for: .milliseconds(50))
        let cancelled = ContinuousClock.now
        download.cancel()
        do { _ = try await download.value; XCTFail("Cancelled download succeeded") }
        catch { XCTAssertTrue(error is CancellationError) }
        XCTAssertLessThan(ContinuousClock.now - cancelled, .seconds(5))
        XCTAssertEqual(client.calls, [.start(url)])
        XCTAssertEqual(client.discarded, ["part"])
    }

    func testAnExpiredLinkIsRenewedOnce() async throws {
        let fixture = try Fixture(url: url)
        defer { fixture.remove() }
        let expired = fixture.directory.appending(path: "expired.xml")
        try Data("AccessDenied".utf8).write(to: expired)
        let fresh = URL(string: "https://test-library.s3.amazonaws.com/library/book.zip?X-Amz-Signature=fresh")!
        let link = BookDownload(url: fresh, bytes: fixture.book.bytes, sha256: fixture.book.sha256)
        let client = ScriptedClient([.failure(Self.lost("part")), .success((expired, fixture.response(403))),
                                     .success((fixture.file, fixture.response(200)))])
        let service = BookDownloadService(client: client, resumeDelays: Self.noDelays)
        let downloaded = try await service.download(fixture.book) { link }
        defer { try? FileManager.default.removeItem(at: downloaded) }
        XCTAssertEqual(client.calls, [.start(url), .resume("part"), .start(fresh)])
        XCTAssertFalse(FileManager.default.fileExists(atPath: expired.path))
    }

    func testARenewedLinkToAnotherFileOrPlaceIsRefused() async throws {
        let fixture = try Fixture(url: url)
        defer { fixture.remove() }
        for (link, expected) in [
            (BookDownload(url: url, bytes: fixture.book.bytes + 1, sha256: fixture.book.sha256), BookDownloadError.invalidMetadata),
            (BookDownload(url: URL(string: "https://evil.test/book.zip")!, bytes: fixture.book.bytes, sha256: fixture.book.sha256), .invalidAddress),
        ] {
            let client = ScriptedClient([.failure(Self.lost("part")), .success((fixture.file, fixture.response(403)))])
            do {
                _ = try await BookDownloadService(client: client, resumeDelays: Self.noDelays).download(fixture.book) { link }
                XCTFail("A wrong link accepted")
            } catch { XCTAssertEqual(error as? BookDownloadError, expected) }
            XCTAssertEqual(client.calls, [.start(url), .resume("part")])
        }
    }

    /// The real session against a server that drops the connection halfway: the second request asks only for the rest.
    func testURLSessionResumesFromTheReceivedBytes() async throws {
        let body = Data((0..<4_000_000).map { UInt8(truncatingIfNeeded: $0 &* 31 >> 3) })
        let server = try await DroppingServer(body: body, dropAfter: 2_500_000)
        defer { server.stop() }
        let client = URLSessionBookDownloadClient()
        var partial: Data?
        do { _ = try await client.download(for: URLRequest(url: server.url)); XCTFail("A broken transfer succeeded") }
        catch let error as URLError {
            XCTAssertEqual(error.code, .networkConnectionLost)
            partial = error.downloadTaskResumeData
        }
        let (file, response) = try await client.download(resumeFrom: XCTUnwrap(partial))
        defer { try? FileManager.default.removeItem(at: file) }
        XCTAssertEqual(response.statusCode, 206)
        XCTAssertEqual(try Data(contentsOf: file), body)
        let offsets = server.offsets
        XCTAssertEqual(offsets.count, 2)
        XCTAssertEqual(offsets.first, 0)
        XCTAssertGreaterThan(try XCTUnwrap(offsets.last), 0)
    }

    /// An expired link answers the resumed request with 403, which must reach the service as a response.
    func testURLSessionReportsTheRefusalOfAResumedRequest() async throws {
        let server = try await DroppingServer(body: Data(count: 4_000_000), dropAfter: 2_500_000, refusesRest: true)
        defer { server.stop() }
        let client = URLSessionBookDownloadClient()
        var partial: Data?
        do { _ = try await client.download(for: URLRequest(url: server.url)); XCTFail("A broken transfer succeeded") }
        catch let error as URLError { partial = error.downloadTaskResumeData }
        let (file, response) = try await client.download(resumeFrom: XCTUnwrap(partial))
        try? FileManager.default.removeItem(at: file)
        XCTAssertEqual(response.statusCode, 403)
    }

    func testDiscardDeletesTheReceivedPart() async throws {
        func transfers() throws -> Set<String> {
            Set(try FileManager.default.contentsOfDirectory(atPath: FileManager.default.temporaryDirectory.path)
                .filter { $0.hasPrefix("CFNetworkDownload_") })
        }
        let before = try transfers()
        let server = try await DroppingServer(body: Data(count: 4_000_000), dropAfter: 2_500_000)
        defer { server.stop() }
        let client = URLSessionBookDownloadClient()
        var partial: Data?
        do { _ = try await client.download(for: URLRequest(url: server.url)); XCTFail("A broken transfer succeeded") }
        catch let error as URLError { partial = error.downloadTaskResumeData }
        XCTAssertEqual(try transfers().subtracting(before).count, 1)
        client.discard(try XCTUnwrap(partial))
        for _ in 0..<100 where try !transfers().subtracting(before).isEmpty { try await Task.sleep(for: .milliseconds(50)) }
        XCTAssertEqual(try transfers().subtracting(before), [])
    }

    private static let noDelays = [Duration](repeating: .zero, count: 5)

    private static func lost(_ resumeData: String, code: URLError.Code = .networkConnectionLost) -> URLError {
        URLError(code, userInfo: [NSURLSessionDownloadTaskResumeData: Data(resumeData.utf8)])
    }

    private struct Fixture {
        let directory: URL
        let file: URL
        let data = Data("A downloaded book fixture".utf8)
        let response: HTTPURLResponse
        let book: BookDownload
        init(url: URL) throws {
            directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            file = directory.appending(path: "network-download.tmp")
            try data.write(to: file)
            response = HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!
            book = BookDownload(url: url, bytes: Int64(data.count),
                sha256: SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined())
        }
        func response(_ status: Int) -> HTTPURLResponse {
            HTTPURLResponse(url: book.url, statusCode: status, httpVersion: nil, headerFields: nil)!
        }
        func remove() { try? FileManager.default.removeItem(at: directory) }
    }

    /// Answers the attempts in turn and remembers what each of them asked for.
    private final class ScriptedClient: BookDownloadClient {
        enum Call: Equatable { case start(URL?), resume(String) }
        private struct State { var results: [Result<(URL, HTTPURLResponse), URLError>]; var calls: [Call] = []; var discarded: [String] = [] }
        private let state: Mutex<State>
        init(_ results: [Result<(URL, HTTPURLResponse), URLError>]) { state = Mutex(State(results: results)) }
        var calls: [Call] { state.withLock { $0.calls } }
        var discarded: [String] { state.withLock { $0.discarded } }
        func download(for request: URLRequest) async throws -> (URL, HTTPURLResponse) { try next(.start(request.url)) }
        func download(resumeFrom data: Data) async throws -> (URL, HTTPURLResponse) { try next(.resume(String(decoding: data, as: UTF8.self))) }
        func discard(_ resumeData: Data) { state.withLock { $0.discarded.append(String(decoding: resumeData, as: UTF8.self)) } }
        private func next(_ call: Call) throws -> (URL, HTTPURLResponse) {
            try state.withLock { state in
                state.calls.append(call)
                guard !state.results.isEmpty else { throw URLError(.badServerResponse) }
                return try state.results.removeFirst().get()
            }
        }
    }

    private final class RequestLog: Sendable {
        private let seen = Mutex<[Int]>([])
        var offsets: [Int] { seen.withLock { $0 } }
        /// Returns the number of requests so far.
        func add(_ offset: Int) -> Int { seen.withLock { $0.append(offset); return $0.count } }
    }

    /// Sends the file like S3, but the answer to the first request ends in the middle.
    private final class DroppingServer: Sendable {
        let url: URL
        private let listener: NWListener
        private let requests = RequestLog()
        var offsets: [Int] { requests.offsets }

        init(body: Data, dropAfter: Int, refusesRest: Bool = false) async throws {
            let listener = try NWListener(using: .tcp, on: .any)
            let queue = DispatchQueue(label: "DroppingServer")
            let requests = self.requests
            listener.newConnectionHandler = { connection in
                connection.start(queue: queue)
                connection.receive(minimumIncompleteLength: 1, maximumLength: 65536) { data, _, _, _ in
                    let head = String(decoding: data ?? Data(), as: UTF8.self)
                    let range = head.firstMatch(of: /(?i)range: bytes=(\d+)-/)
                    let offset = range.flatMap { Int($0.1) } ?? 0
                    let first = requests.add(offset) == 1
                    var answer = Data()
                    if range != nil, refusesRest {
                        answer.append(Data("HTTP/1.1 403 Forbidden\r\nContent-Length: 6\r\nConnection: close\r\n\r\ndenied".utf8))
                    } else {
                        let status = range == nil ? "200 OK" : "206 Partial Content\r\nContent-Range: bytes \(offset)-\(body.count - 1)/\(body.count)"
                        answer.append(Data("""
                            HTTP/1.1 \(status)\r\nContent-Length: \(body.count - offset)\r\nAccept-Ranges: bytes\r\nETag: "book"\r\n\
                            Last-Modified: Sat, 26 Dec 2026 10:00:00 GMT\r\nConnection: close\r\n\r\n
                            """.utf8))
                        answer.append(first ? body.prefix(dropAfter) : body.dropFirst(offset))
                    }
                    connection.send(content: answer, contentContext: .finalMessage, completion: .contentProcessed { _ in })
                }
            }
            await withCheckedContinuation { (ready: CheckedContinuation<Void, Never>) in
                listener.stateUpdateHandler = { if case .ready = $0 { listener.stateUpdateHandler = nil; ready.resume() } }
                listener.start(queue: queue)
            }
            self.listener = listener
            url = URL(string: "http://127.0.0.1:\(listener.port!.rawValue)/book.zip")!
        }

        func stop() { listener.cancel() }
    }

    private actor StubClient: BookDownloadClient {
        let file: URL
        let response: HTTPURLResponse
        private var requests: [URLRequest] = []
        init(file: URL, response: HTTPURLResponse) { self.file = file; self.response = response }
        func download(for request: URLRequest) async throws -> (URL, HTTPURLResponse) {
            requests.append(request)
            return (file, response)
        }
        func download(resumeFrom data: Data) async throws -> (URL, HTTPURLResponse) { throw URLError(.unsupportedURL) }
        nonisolated func discard(_ resumeData: Data) {}
        func captured() -> [URLRequest] { requests }
    }

    private actor PausedClient: BookDownloadClient {
        let file: URL
        let response: HTTPURLResponse
        private var release: CheckedContinuation<Void, Never>?
        private var started: CheckedContinuation<Void, Never>?
        init(file: URL, response: HTTPURLResponse) { self.file = file; self.response = response }
        func download(for request: URLRequest) async throws -> (URL, HTTPURLResponse) {
            await withCheckedContinuation { continuation in
                release = continuation; started?.resume(); started = nil
            }
            return (file, response)
        }
        func download(resumeFrom data: Data) async throws -> (URL, HTTPURLResponse) { throw URLError(.unsupportedURL) }
        nonisolated func discard(_ resumeData: Data) {}
        func waitUntilStarted() async {
            if release == nil { await withCheckedContinuation { started = $0 } }
        }
        func finish() { release?.resume(); release = nil }
    }
}

/// R3-IOS1-04: a book of 46 MB stayed in the temporary directory after the app was closed during its import.
final class AbandonedDownloadTests: XCTestCase {
    func testOnlyDownloadsAreRemoved() throws {
        let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        for name in ["book-download-\(UUID()).zip", "CFNetworkDownload_nUloCh.tmp", "notes.zip", "backup-import-example.json"] {
            try Data("x".utf8).write(to: directory.appending(path: name))
        }
        BookDownloadService.removeAbandonedDownloads(in: directory)
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: directory.path).sorted(), ["backup-import-example.json", "notes.zip"])
    }
}
