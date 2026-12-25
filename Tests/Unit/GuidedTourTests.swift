import XCTest
@testable import ForeignLanguageLearner

@MainActor final class GuidedTourTests: XCTestCase {
    private func defaults() throws -> UserDefaults {
        let name = "tour-tests-\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: name))
        defaults.removePersistentDomain(forName: name)
        return defaults
    }

    /// Done on the last step must finish the stage before the learner's next tap: the selection stage starts
    /// only when the reader stage is already recorded as completed.
    func testDoneOnTheLastStepCompletesTheStageAtOnce() async throws {
        let defaults = try defaults()
        let tour = GuidedTour(defaults: defaults)
        for step in [TourStep.play, .position, .text] { tour.register(step, visible: true) }
        tour.start(.reader)
        XCTAssertEqual(tour.stage, .reader)
        try await Task.sleep(for: .seconds(1))
        XCTAssertEqual(tour.current, .play)
        tour.next()
        try await Task.sleep(for: .seconds(1))
        XCTAssertEqual(tour.current, .position)
        tour.next()
        try await Task.sleep(for: .seconds(1))
        XCTAssertEqual(tour.current, .text)
        XCTAssertEqual(tour.position?.index, 3)
        XCTAssertEqual(tour.position?.count, 3)
        tour.next()
        XCTAssertTrue(tour.isCompleted(.reader), "finished synchronously, without the popover delay")
        XCTAssertNil(tour.stage)
        XCTAssertNil(tour.current)
        XCTAssertTrue(defaults.bool(forKey: OnboardingStep.reading.key))
        tour.register(.add, visible: true)
        tour.start(.selection)
        XCTAssertEqual(tour.stage, .selection, "the next stage can start right after Done")
        tour.cancel()
    }

    /// A slow phone lays the reader out later than the delay: the tour used to end unseen, and for good.
    func testAStageWaitsForControlsThatAppearLaterThanTheDelay() async throws {
        let defaults = try defaults()
        let tour = GuidedTour(defaults: defaults)
        tour.start(.reader)
        try await Task.sleep(for: .milliseconds(1_500))
        XCTAssertEqual(tour.stage, .reader)
        XCTAssertFalse(defaults.bool(forKey: GuidedTour.Stage.reader.key))
        // The text comes first; the player, which is the first step, a moment later.
        tour.register(.text, visible: true)
        try await Task.sleep(for: .milliseconds(300))
        tour.register(.play, visible: true)
        try await Task.sleep(for: .seconds(1))
        XCTAssertEqual(tour.current, .play)
        XCTAssertEqual(tour.position?.index, 1)
        XCTAssertEqual(tour.position?.count, 2)
        tour.cancel()
    }

    func testSkipAndCompletedStagesDoNotStartAgain() throws {
        let defaults = try defaults()
        let tour = GuidedTour(defaults: defaults)
        tour.register(.play, visible: true)
        tour.start(.reader)
        tour.skipAll()
        XCTAssertNil(tour.stage)
        XCTAssertFalse(tour.isAllowed)
        tour.start(.selection)
        XCTAssertNil(tour.stage)
    }

    /// "Show tutorial" runs both stages again, whatever was completed, skipped or turned off before.
    func testRestartRunsBothStagesAfterSkippingAndWithTipsOff() async throws {
        let defaults = try defaults()
        defaults.set(false, forKey: OnboardingPreferences.enabledKey)
        let tour = GuidedTour(defaults: defaults)
        for step in [TourStep.text, .add] { tour.register(step, visible: true) }
        tour.start(.reader)
        XCTAssertNil(tour.stage, "Tips are off")
        tour.restart()
        XCTAssertEqual(tour.stage, .reader)
        tour.skipAll()
        XCTAssertFalse(tour.isRunning)
        tour.start(.reader)
        XCTAssertNil(tour.stage, "Skipping ends the request")
        tour.restart()
        try await Task.sleep(for: .seconds(1))
        XCTAssertFalse(tour.showsSkipNote, "A tutorial started again needs no note")
        XCTAssertEqual(tour.current, .text)
        tour.next()
        tour.start(.selection)
        XCTAssertEqual(tour.stage, .selection)
        try await Task.sleep(for: .seconds(1))
        tour.next()
        XCTAssertTrue(tour.isCompleted(.selection))
        XCTAssertFalse(tour.isRequested)
    }
}
