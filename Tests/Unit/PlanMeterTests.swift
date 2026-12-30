import XCTest
@testable import ForeignLanguageLearner

final class PlanMeterTests: XCTestCase {
    private func allowance(premium: Bool, used: Int, limit: Int) -> LibraryAllowance {
        LibraryAllowance(premium: premium, premiumExpiresAt: nil, modelRequests: .init(limit: limit, used: used, remaining: max(0, limit - used)))
    }

    private func usage(seconds: Int64 = 0, bytes: Int64 = 0) -> AlignmentUsage {
        AlignmentUsage(audioSeconds: .init(limit: 72_000, used: seconds), jobsToday: .init(limit: 10, used: 0),
                       storageBytes: .init(limit: 10_000_000_000, used: bytes), hoursResetAt: 0)
    }

    func testPremiumHasRequestsHoursAndStorage() {
        let meters = PlanMeter.all(allowance: allowance(premium: true, used: 4_000, limit: 5_000), usage: usage(seconds: 18_000))
        XCTAssertEqual(meters.map(\.id), ["requests", "hours", "storage"])
        XCTAssertEqual(meters.map(\.share), [0.8, 0.25, 0])
        XCTAssertEqual(meters.map(\.nearlyUsed), [true, false, false])
    }

    func testTheRequestsDoNotWaitForTheHours() {
        XCTAssertEqual(PlanMeter.all(allowance: allowance(premium: true, used: 1, limit: 5_000), usage: nil).map(\.id), ["requests"])
    }

    func testTheFreePlanShowsStorageOnlyWhileSomethingIsKept() {
        let free = allowance(premium: false, used: 40, limit: 100)
        XCTAssertEqual(PlanMeter.all(allowance: free, usage: usage()).map(\.id), ["requests"])
        XCTAssertEqual(PlanMeter.all(allowance: free, usage: usage(bytes: 1)).map(\.id), ["requests", "storage"])
    }

    func testAGuestAndAnOperatorHaveNone() {
        XCTAssertTrue(PlanMeter.all(allowance: nil, usage: usage()).isEmpty)
    }

    /// The storage may pass its limit, and a bar cannot be longer than its track.
    func testAShareStaysWithinTheBar() {
        let meters = PlanMeter.all(allowance: allowance(premium: true, used: 5_000, limit: 5_000), usage: usage(bytes: 11_000_000_000))
        XCTAssertEqual(meters.first?.share, 1)
        XCTAssertEqual(meters.last?.share, 1)
    }
}
