import SwiftData
import UIKit
import XCTest
@testable import ForeignLanguageLearner

private actor CountingAnalysisFixture: ContextAnalysisServing {
    private(set) var requests: [ContextAnalysisRequest] = []
    private var failing: Set<String>
    /// The first request for each of `failing` is refused.
    init(failing: Set<String> = []) { self.failing = failing }
    func analyze(_ request: ContextAnalysisRequest) async throws -> ContextualPhraseResult {
        requests.append(request)
        if failing.remove(request.selectedText) != nil { throw ContextAnalysisError.rateLimited }
        return .init(directTranslation: "Перевод: \(request.selectedText)", contextExplanation: "")
    }
}

@MainActor final class ParallelTextTests: XCTestCase {
    private var defaults: UserDefaults!

    override func setUp() {
        super.setUp()
        defaults = UserDefaults(suiteName: "parallel-text-tests-\(UUID().uuidString)")
    }

    private func fixture() async throws -> (ModelContainer, LearningItem, ReadingVocabularyStore) {
        let container = try ModelContainer(for: LearningItem.self, DictionaryEntry.self,
            ReadVocabularyWord.self, ReadVocabularyBatch.self, UserActivityEvent.self,
            SentenceTranslation.self, BookSentenceTranslation.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true))
        let item = LearningItem(id: UUID(), title: "Story", mediaKind: "audio", mediaFilename: "",
                                transcriptFilename: "story.txt", duration: 0, segments: [])
        item.sourceLanguageCode = "en"; item.readingVocabularyMigrationVersion = 1
        container.mainContext.insert(item); try container.mainContext.save()
        let vocabulary = ReadingVocabularyStore()
        await vocabulary.start(context: container.mainContext)
        return (container, item, vocabulary)
    }

    private func waitFor(_ predicate: @MainActor () -> Bool, line: UInt = #line) async throws {
        for _ in 0..<300 {
            if predicate() { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTFail("Condition did not complete", line: line)
    }

    private func show(_ coordinator: BookAutoTranslationCoordinator, text: String, range: NSRange,
                      lookahead: [NSRange] = [], item: LearningItem, vocabulary: ReadingVocabularyStore,
                      context: ModelContext, service: any ContextAnalysisServing) {
        coordinator.pageVisible(range, document: .init(segments: [.init(start: nil, end: nil, text: text)]), item: item, scope: "full",
                                vocabulary: vocabulary, context: context, service: service, lookahead: lookahead)
    }

    // MARK: Settings

    func testModeIsRememberedPerBookAndOptionsAreDeviceWide() {
        let book = UUID(), other = UUID()
        XCTAssertEqual(ParallelTextSettings.mode(for: book, defaults: defaults), .off)
        ParallelTextSettings.setMode(.columns, for: book, defaults: defaults)
        XCTAssertEqual(ParallelTextSettings.mode(for: book, defaults: defaults), .columns)
        XCTAssertEqual(ParallelTextSettings.mode(for: other, defaults: defaults), .off)
        XCTAssertEqual(defaults.string(forKey: "reader.parallel-text.\(book.uuidString)"), "columns")
        let options = ParallelTextSettings.Options.current(defaults)
        XCTAssertEqual(options, .init(onlyNewWords: true, audioFirst: false, prefetch: false))
        XCTAssertEqual(ParallelTextMode.columns.effective(forWidth: 599), .under)
        XCTAssertEqual(ParallelTextMode.columns.effective(forWidth: 600), .columns)
        // A phone on its side shows two columns, a tablet what was chosen; the other modes do not depend on the width.
        XCTAssertEqual(ParallelTextMode.under.effective(forWidth: 750, phoneOnItsSide: true), .columns)
        XCTAssertEqual(ParallelTextMode.under.effective(forWidth: 560, phoneOnItsSide: true), .under)
        XCTAssertEqual(ParallelTextMode.under.effective(forWidth: 820), .under)
        XCTAssertEqual(ParallelTextMode.tap.effective(forWidth: 750, phoneOnItsSide: true), .tap)
        XCTAssertEqual(ParallelTextMode.off.effective(forWidth: 750, phoneOnItsSide: true), .off)
        let coordinator = BookAutoTranslationCoordinator(defaults: defaults)
        coordinator.open(itemID: book)
        XCTAssertEqual(coordinator.mode, .columns)
        coordinator.setMode(.off)
        XCTAssertNil(defaults.string(forKey: "reader.parallel-text.\(book.uuidString)"))
    }

    // MARK: Coordinator

    func testEverySentenceIsTranslatedWhenOnlyNewWordsIsOffWithoutLearningKnownOnes() async throws {
        let (container, item, vocabulary) = try await fixture()
        let text = "Cats run. Dogs sleep."
        ReadingKnowledge.insert(try ReadingKnowledge.encode(["cats", "run"]), language: "en", context: container.mainContext)
        try container.mainContext.save(); try vocabulary.reload(context: container.mainContext)
        let coordinator = BookAutoTranslationCoordinator(defaults: defaults), service = CountingAnalysisFixture()
        coordinator.setOptions(.init(onlyNewWords: false, audioFirst: true, prefetch: false))
        show(coordinator, text: text, range: NSRange(location: 0, length: text.utf16.count),
             item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        coordinator.setMode(.under)
        try await waitFor { coordinator.pendingCount == 0 }
        let requests = await service.requests
        XCTAssertEqual(requests.map(\.selectedText), ["Cats run.", "Dogs sleep."])
        XCTAssertEqual(coordinator.translations.map(\.translation), ["Перевод: Cats run.", "Перевод: Dogs sleep."])
        XCTAssertEqual(vocabulary.forms(for: "en"), ["cats", "run", "dogs", "sleep"])
        XCTAssertEqual(coordinator.layoutRevision, 3, "Opening, the mode change and the finished page lay the pages out; sentences do not")
    }

    /// LIVE-01: the model gets the sentence as it is read, not as the subtitles wrap it.
    func testASentenceOfTwoCuesIsAskedForWithoutTheirLineBreaks() async throws {
        let (container, item, vocabulary) = try await fixture()
        let document = TranscriptDocument(segments: [.init(start: 0, end: 5, text: "Mój najlepszy\nprzyjaciel na"),
                                                     .init(start: 5, end: 9, text: "świecie.")])
        let coordinator = BookAutoTranslationCoordinator(defaults: defaults), service = CountingAnalysisFixture()
        coordinator.setOptions(.init(onlyNewWords: false, audioFirst: true, prefetch: false))
        let whole = NSRange(location: 0, length: document.text.utf16.count)
        coordinator.pageVisible(whole, document: document, item: item, scope: "full", vocabulary: vocabulary,
                                context: container.mainContext, service: service)
        coordinator.setMode(.under)
        try await waitFor { coordinator.pendingCount == 0 }
        let requests = await service.requests
        XCTAssertEqual(requests.map(\.selectedText), ["Mój najlepszy przyjaciel na świecie."])
        XCTAssertEqual(requests.map(\.contextFragment), ["Mój najlepszy przyjaciel na świecie."])
        XCTAssertEqual(coordinator.translations.map(\.range), [whole])
    }

    func testPrefetchTranslatesNextPagesWithoutBlockingOrLearning() async throws {
        let (container, item, vocabulary) = try await fixture()
        let text = "Cats run. Dogs sleep. Birds sing."
        let page = NSRange(location: 0, length: 9), next = NSRange(location: 10, length: text.utf16.count - 10)
        let coordinator = BookAutoTranslationCoordinator(defaults: defaults, networkIsUnmetered: { true })
        let service = CountingAnalysisFixture()
        coordinator.setOptions(.init(onlyNewWords: true, audioFirst: true, prefetch: true))
        show(coordinator, text: text, range: page, lookahead: [next],
             item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        coordinator.setMode(.tap)
        XCTAssertEqual(coordinator.pendingCount, 1, "Only the visible sentence blocks the page")
        try await waitFor { coordinator.translations.count == 3 }
        let requests = await service.requests
        XCTAssertEqual(requests.map(\.selectedText), ["Cats run.", "Dogs sleep.", "Birds sing."])
        XCTAssertEqual(vocabulary.forms(for: "en"), ["cats", "run"], "Translating ahead learns nothing")
        XCTAssertEqual(try container.mainContext.fetchCount(FetchDescriptor<BookSentenceTranslation>()), 3)
        // Turning the page finds the sentences translated; their words are learnt then.
        show(coordinator, text: text, range: next, item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        try await waitFor { coordinator.pendingCount == 0 }
        let later = await service.requests.count
        XCTAssertEqual(later, 3, "Cached translations are not requested again")
        XCTAssertEqual(vocabulary.forms(for: "en"), ["cats", "run", "dogs", "sleep", "birds", "sing"])
    }

    func testVisibleSentencesGoBeforeQueuedPrefetchAndStalePrefetchIsDropped() async throws {
        let (container, item, vocabulary) = try await fixture()
        let text = "Cats run. Dogs sleep. Birds sing. Fish swim."
        let pages = BookSentenceRanges.ranges(in: text)
        let coordinator = BookAutoTranslationCoordinator(defaults: defaults, networkIsUnmetered: { true })
        let service = CountingAnalysisFixture()
        coordinator.setOptions(.init(onlyNewWords: true, audioFirst: true, prefetch: true))
        show(coordinator, text: text, range: pages[0], lookahead: [pages[1], pages[2]],
             item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        coordinator.setMode(.tap)
        // The reader jumps on before the worker got to the pages translated ahead.
        show(coordinator, text: text, range: pages[3], lookahead: [pages[2]],
             item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        try await waitFor { coordinator.translations.count == 3 }
        let requests = await service.requests
        XCTAssertEqual(requests.map(\.selectedText), ["Cats run.", "Fish swim.", "Birds sing."])
    }

    func testFailedPrefetchIsSilentAndAskedAgainWhenVisible() async throws {
        let (container, item, vocabulary) = try await fixture()
        let text = "Cats run. Dogs sleep. Birds sing."
        let pages = BookSentenceRanges.ranges(in: text)
        let coordinator = BookAutoTranslationCoordinator(defaults: defaults, networkIsUnmetered: { true })
        let service = CountingAnalysisFixture(failing: ["Dogs sleep."])
        coordinator.setOptions(.init(onlyNewWords: true, audioFirst: true, prefetch: true))
        show(coordinator, text: text, range: pages[0], lookahead: [pages[1], pages[2]],
             item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        coordinator.setMode(.tap)
        try await waitFor { coordinator.translations.count == 2 }
        show(coordinator, text: text, range: pages[1], item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        XCTAssertNil(coordinator.errorMessage)
        try await waitFor { coordinator.translations.count == 3 }
        XCTAssertNil(coordinator.errorMessage)
    }

    func testPrefetchStaysOffOnMeteredNetworks() async throws {
        let (container, item, vocabulary) = try await fixture()
        let text = "Cats run. Dogs sleep."
        let coordinator = BookAutoTranslationCoordinator(defaults: defaults, networkIsUnmetered: { false })
        let service = CountingAnalysisFixture()
        coordinator.setOptions(.init(onlyNewWords: true, audioFirst: true, prefetch: true))
        show(coordinator, text: text, range: NSRange(location: 0, length: 9), lookahead: [NSRange(location: 10, length: 11)],
             item: item, vocabulary: vocabulary, context: container.mainContext, service: service)
        coordinator.setMode(.tap)
        try await waitFor { coordinator.pendingCount == 0 }
        let requests = await service.requests
        XCTAssertEqual(requests.map(\.selectedText), ["Cats run."])
    }

    // MARK: Layout

    func testDisplayTextTurnsTheSpaceAfterEachSentenceIntoALineBreakKeepingOffsets() {
        let text = "Cats run.  Dogs sleep.\nBirds sing."
        let sentences = BookSentenceRanges.ranges(in: text)
        let display = ParallelTextPlan.displayText(text, sentences: sentences)
        XCTAssertEqual(display, "Cats run.\n Dogs sleep.\nBirds sing.")
        XCTAssertEqual(display.utf16.count, text.utf16.count)
    }

    func testPagesReserveTheTranslationHeightsAndKeepSentencesWhole() throws {
        let sentences = (0..<30).map { "Sentence number \($0) has a few words in it." }
        let text = sentences.joined(separator: " ")
        let ranges = BookSentenceRanges.ranges(in: text)
        let display = ParallelTextPlan.displayText(text, sentences: ranges)
        let size = CGSize(width: 390, height: 500)
        let category = UIContentSizeCategory.large.rawValue
        let traits = UITraitCollection(preferredContentSizeCategory: .large)
        let translations = ranges.map { TranslatedBookSentence(range: $0, text: (text as NSString).substring(with: $0),
                                                               translation: "Довольно длинный перевод, который занимает две строки на экране телефона.") }
        let plain = try BookTextPagination.ranges(text: display, size: size, scale: 1, category: category, phrases: ranges)
        let plan = ParallelTextPlan(mode: .under, translations: translations, width: size.width, traits: traits, scale: 1)
        XCTAssertFalse(plan.isEmpty)
        XCTAssertGreaterThan(try XCTUnwrap(plan.entry(endingAt: NSMaxRange(ranges[0]))).height, 20)
        let withTranslations = try BookTextPagination.ranges(text: display, size: size, scale: 1, category: category,
                                                             phrases: ranges, plan: plan)
        XCTAssertGreaterThan(withTranslations.count, plain.count, "Translations take room, so there are more pages")
        XCTAssertEqual(withTranslations.map { (display as NSString).substring(with: $0) }.joined(), display)
        for sentence in ranges {
            XCTAssertEqual(withTranslations.filter { NSIntersectionRange($0, sentence).length > 0 }.count, 1, "A sentence never straddles pages")
        }
        // The page really fits: laying the first page out with the same delegate stays inside the page height.
        let first = withTranslations[0]
        let storage = NSTextStorage(string: (display as NSString).substring(with: first), attributes: [
            .font: ReadingTypography.font(compatibleWith: traits, scale: 1), .paragraphStyle: ReadingTypography.paragraph(compatibleWith: traits)])
        let manager = NSLayoutManager(), spacing = ParallelTextSpacing(plan: plan, base: first.location)
        manager.delegate = spacing
        let container = NSTextContainer(size: CGSize(width: plan.geometry.textWidth, height: .greatestFiniteMagnitude))
        storage.addLayoutManager(manager); manager.addTextContainer(container)
        manager.ensureLayout(for: container)
        XCTAssertLessThanOrEqual(manager.usedRect(for: container).height, size.height - 32)
        withExtendedLifetime(spacing) {}
    }

    /// On a phone on its side a long sentence is a page of its own. Its page ended without the line break that holds the room for
    /// the translation, and the translation lay over the sentence.
    func testNoTranslationLiesOverTheTextWhateverThePageEndsWith() throws {
        let clause = "stary listonosz szedł powoli przez cały park i długo patrzył na wysokie drzewa"
        let text = (0..<12).map { ([ "Zdanie \($0)"] + Array(repeating: clause, count: [1, 2, 0, 5][$0 % 4])).joined(separator: ", ") + "." }
            .joined(separator: " \n") + " Kosztuje 3.14 zł."
        let reading = text.replacingOccurrences(of: "\n", with: " ")
        let sentences = BookSentenceRanges.ranges(in: text)
        let display = ParallelTextPlan.displayText(reading, sentences: sentences)
        let traits = UITraitCollection(preferredContentSizeCategory: .large)
        let translations = sentences.map { TranslatedBookSentence(range: $0, text: (text as NSString).substring(with: $0),
                                                                  translation: (text as NSString).substring(with: $0)) }
        for (mode, size) in [(ParallelTextMode.under, CGSize(width: 390, height: 500)), (.under, CGSize(width: 750, height: 170)),
                             (.columns, CGSize(width: 750, height: 170))] {
            let plan = ParallelTextPlan(mode: mode, translations: translations, width: size.width, traits: traits, scale: 1)
            let pages = try BookTextPagination.ranges(text: display, size: size, scale: 1, category: UIContentSizeCategory.large.rawValue,
                                                      phrases: sentences, plan: plan)
            XCTAssertEqual(pages.map { (display as NSString).substring(with: $0) }.joined(), display)
            var drawn = 0
            for page in pages {
                let pageText = BookTextPagination.pageText((display as NSString).substring(with: page))
                XCTAssertFalse(pageText.first!.isWhitespace, "A page does not start with white space")
                let storage = NSTextStorage(string: pageText, attributes: [
                    .font: ReadingTypography.font(compatibleWith: traits, scale: 1), .paragraphStyle: ReadingTypography.paragraph(compatibleWith: traits)])
                let manager = TranscriptLayoutManager(), spacing = ParallelTextSpacing(plan: plan, base: page.location)
                manager.delegate = spacing
                let container = NSTextContainer(size: CGSize(width: plan.geometry.textWidth, height: .greatestFiniteMagnitude))
                storage.addLayoutManager(manager); manager.addTextContainer(container)
                manager.setParallel(plan, base: page.location, revealedEnd: nil)
                manager.ensureLayout(for: container)
                var taken: [CGRect] = []
                manager.enumerateLineFragments(forGlyphRange: manager.glyphRange(for: container)) { _, used, _, _, _ in
                    taken.append(CGRect(x: used.minX, y: used.minY, width: used.width, height: ReadingTypography.font(compatibleWith: traits, scale: 1).lineHeight))
                }
                for entry in plan.entries(intersecting: page) {
                    let rect = try XCTUnwrap(manager.translationRect(of: entry), "\(mode) has no room for \(entry.translation)")
                    XCTAssertFalse(taken.contains { $0.intersects(rect.insetBy(dx: 1, dy: 1)) }, "\(mode), page \(page): \(entry.translation)")
                    XCTAssertGreaterThanOrEqual(rect.minY, 0)
                    taken.append(rect); drawn += 1
                }
                withExtendedLifetime(spacing) {}
            }
            XCTAssertEqual(drawn, 13, "Every sentence has its translation, the two parts of 3.14 one")
        }
    }

    func testColumnsGeometrySplitsTheContentWidth() {
        let geometry = ParallelTextPlan.Geometry.make(mode: .columns, width: 800)
        let content: CGFloat = 800 - 2 * max(24, (800 - 680) / 2)
        XCTAssertEqual(geometry.textWidth + geometry.extraRightInset, content)
        XCTAssertEqual(geometry.columnX, geometry.textWidth + 24)
        XCTAssertEqual(geometry.translationWidth, content - geometry.textWidth - 24)
        let under = ParallelTextPlan.Geometry.make(mode: .under, width: 390)
        XCTAssertEqual(under.extraRightInset, 0)
        XCTAssertEqual(under.textWidth, 390 - 48)
    }
}
