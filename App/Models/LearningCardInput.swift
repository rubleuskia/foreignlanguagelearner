import Foundation

/// Decides which touches of a practice round count. The first answer to a card is final, and a card is answered only by
/// someone who has seen it:
/// - from the moment a swiped card starts to leave, neither a button nor a gesture acts until the next card stands;
/// - a touch acts on what was on screen when the finger came down, so one made before the screen changed is dropped;
/// - a fast series of taps acts once. The first tap changes what lies under the finger ("Right" becomes "Check", then
///   "Right" of the next card, or "Done"), and the taps that follow at that pace were meant for the first control.
///
/// Times are those of the touches themselves (system uptime), not of the handlers: saving an answer and drawing the next
/// card delay the taps made meanwhile, and by the handlers' clock a fast second tap would look like a deliberate one.
@MainActor final class LearningCardInput {
    struct Departure: Equatable {
        let presentationID: UUID
        let right: Bool
    }
    private struct Touch {
        let began: TimeInterval
        let continuesSeries: Bool
    }

    /// Longer than the pause between the taps of one double or triple tap (the system allows about 0.35 s).
    nonisolated static let seriesInterval: TimeInterval = 0.4

    /// The swiped card on its way out and the answer it carries.
    private(set) var departure: Departure?
    private var lastTouch: TimeInterval?
    /// The touch behind the next action; nil for VoiceOver and other activations that are not touches.
    private var touch: Touch?
    private var screenChanged: TimeInterval = 0

    func touchBegan(at time: TimeInterval) {
        touch = Touch(began: time, continuesSeries: lastTouch.map { time - $0 < Self.seriesInterval } ?? false)
        lastTouch = time
    }

    /// Whether the touch that has just ended acts. Asked once per action.
    func acceptsAction() -> Bool {
        defer { touch = nil }
        guard departure == nil else { return false }
        guard let touch else { return true }
        return !touch.continuesSeries && touch.began >= screenChanged
    }

    /// The controls under the finger are different from now on.
    func screenDidChange(at time: TimeInterval = ProcessInfo.processInfo.systemUptime) { screenChanged = time }

    /// A swipe answers a card; returns false when the card is already answered or has only just been revealed.
    func beginDeparture(presentationID: UUID, right: Bool) -> Bool {
        guard acceptsAction() else { return false }
        departure = Departure(presentationID: presentationID, right: right)
        return true
    }

    /// The card is gone: hands over its answer, once.
    func finishDeparture(at time: TimeInterval = ProcessInfo.processInfo.systemUptime) -> Departure? {
        guard let left = departure else { return nil }
        departure = nil
        screenDidChange(at: time)
        return left
    }
}
