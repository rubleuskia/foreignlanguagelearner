import UIKit
import XCTest
@testable import ForeignLanguageLearner

final class CatalogChapterNamesTests: XCTestCase {
    func testOnlyWhatTellsChaptersApartIsShown() {
        func short(_ names: [String], _ title: String, _ author: String) -> [String] { CatalogChapterNames.short(names, title: title, author: author) }
        XCTAssertEqual(short(["01. Daniel Defoe, Robinson Crusoe, Rozdział pierwszy", "02. Daniel Defoe, Robinson Crusoe, Parę dni na lądzie"], "Robinson Crusoe", "Daniel Defoe"),
                       ["Rozdział pierwszy", "Parę dni na lądzie"])
        XCTAssertEqual(short(["01. Lewis Carroll, Alicja w Krainie Czarów, Rozdział III.  Wyścig szczurów", "02. Lewis Carroll, Alicja w Krainie Czarów, Rozdział IV. Sługa, który"],
                             "Alicja w Krainie Czarów", "Lewis Carroll"), ["Rozdział III. Wyścig szczurów", "Rozdział IV. Sługa, który"])
        // The title of the volume repeats the title of the book.
        XCTAssertEqual(short(["01. Władysław Stanisław Reymont, Chłopi, Chłopi, Część pierwsza - Jesień, Rozdział 1", "02. Władysław Stanisław Reymont, Chłopi, Chłopi, Część pierwsza - Jesień, Rozdział 2"],
                             "Chłopi, Część pierwsza - Jesień", "Władysław Stanisław Reymont"), ["Rozdział 1", "Rozdział 2"])
        // Another spelling of the author.
        XCTAssertEqual(short(["01. Molier, Skąpiec, Akt I", "02. Molier, Skąpiec, Akt II"], "Skąpiec", "Molière (Molier)"), ["Akt I", "Akt II"])
        XCTAssertEqual(short(["Bolesław Prus, Katarynka"], "Katarynka", "Bolesław Prus"), ["Katarynka"])
        XCTAssertEqual(short(["Krzysztof Kamil Baczyński, 1942, 1943, 1944, Wina"], "Wina", "Krzysztof Kamil Baczyński"), ["Wina"])
        XCTAssertEqual(short(["Chapter 1"], "Lalka", "Bolesław Prus"), ["Chapter 1"])
        XCTAssertEqual(short(["A, B, 1 / A, B, 2", "A, B, 3"], "B", "A"), ["A, B, 1 / A, B, 2", "A, B, 3"], "Joined tracks stay as they are")
        XCTAssertEqual(short([], "B", "A"), [])
    }

    func testAChapterNamedByItsNumberIsNotNumberedTwice() {
        let names = CatalogChapterNames.short(["01. Janusz Korczak, Król Maciuś Pierwszy, 1", "02. Janusz Korczak, Król Maciuś Pierwszy, 2"], title: "Król Maciuś Pierwszy", author: "Janusz Korczak")
        XCTAssertEqual(CatalogChapterNames.numbered(names), ["1", "2"])
        XCTAssertEqual(CatalogChapterNames.numbered(["Stopka", "Parę dni na lądzie"]), ["1. Stopka", "2. Parę dni na lądzie"])
    }
}

final class CatalogCoverLoaderTests: XCTestCase {
    private actor Site {
        private(set) var requests = 0
        private var failures: Int
        private let data: Data
        init(failures: Int, data: Data) { self.failures = failures; self.data = data }
        func answer() throws -> Data {
            requests += 1
            if failures > 0 { failures -= 1; throw URLError(.networkConnectionLost) }
            return data
        }
    }
    private let url = URL(string: "https://wolnelektury.pl/media/book/cover/katarynka.jpg")!
    private let directory = FileManager.default.temporaryDirectory.appending(path: "Covers-\(UUID().uuidString)", directoryHint: .isDirectory)
    private var picture: Data { UIGraphicsImageRenderer(size: .init(width: 36, height: 51)).jpegData(withCompressionQuality: 0.8) { $0.fill(.init(x: 0, y: 0, width: 36, height: 51)) } }

    override func tearDown() { try? FileManager.default.removeItem(at: directory) }

    private func loader(_ site: Site) -> CatalogCoverLoader { .init(directory: directory, pause: .milliseconds(1)) { _ in try await site.answer() } }

    func testAFailureIsRepeatedAndTheCoverIsKeptOnTheDevice() async {
        let site = Site(failures: 2, data: picture)
        let image = await loader(site).image(url)
        XCTAssertNotNil(image)
        // The next launch: nothing in memory.
        let again = await loader(site).image(url), requests = await site.requests
        XCTAssertNotNil(again)
        XCTAssertEqual(requests, 3)
    }

    func testARequestCancelledByScrollingIsMadeAgain() async {
        let site = Site(failures: 0, data: picture)
        let loader = CatalogCoverLoader(directory: directory, pause: .milliseconds(1)) { _ in
            try await Task.sleep(for: .milliseconds(50))
            return try await site.answer()
        }
        let first = Task { [url] in await loader.image(url) }
        first.cancel()
        let cancelled = await first.value, second = await loader.image(url)
        XCTAssertNil(cancelled)
        XCTAssertNotNil(second)
    }

    func testAPageInsteadOfAPictureAndAnotherSiteAreRefused() async {
        let site = Site(failures: 0, data: Data("<html>".utf8))
        let page = await loader(site).image(url), requests = await site.requests
        XCTAssertNil(page)
        XCTAssertEqual(requests, 3)
        let other = await loader(site).image(URL(string: "https://example.com/cover.jpg")!), after = await site.requests
        XCTAssertNil(other)
        XCTAssertEqual(after, 3)
    }
}

@MainActor final class CatalogFreeBooksTests: XCTestCase {
    /// The open catalog has the free books under other ids: one book is shown once, free, with the cover and the length.
    func testAFreeBookIsShownOnceWithTheCoverOfItsTwin() {
        func book(_ id: String, _ page: String) -> CatalogBook {
            .init(id: id, title: id, language: "pl", author: "A", genres: ["Nowela"], shelves: ["short-stories"],
                  coverURL: URL(string: "https://wolnelektury.pl/media/book/cover/\(page).jpg"), duration: "26:55", chapterCount: 1, parentID: nil,
                  parentTitle: nil, sourceURL: URL(string: "https://wolnelektury.pl/katalog/lektura/\(page)/")!, sourceVersion: "1")
        }
        let free = LibraryBook(id: "katarynka", title: "Katarynka", language: "pl", bytes: 1, sha256: "s")
        let books = CatalogModel.merged(ready: [free], catalog: [book("wl-katarynka", "katarynka"), book("wl-antek", "antek")])
        XCTAssertEqual(books.map(\.id), ["katarynka", "wl-antek"])
        XCTAssertEqual(books[0].coverURL?.lastPathComponent, "katarynka.jpg")
        XCTAssertEqual(books[0].duration, "26:55")
        XCTAssertEqual(books[0].shelves, ["ready", "short-stories"])
        XCTAssertNotNil(books[0].prepared)
        // Without the open catalog the free books are still there.
        XCTAssertEqual(CatalogModel.merged(ready: [free], catalog: []).map(\.duration), [""])
    }
}
