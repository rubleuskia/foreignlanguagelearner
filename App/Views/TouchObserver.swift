import SwiftUI
import UIKit

extension View {
    /// Reports when each finger comes down anywhere in the window, by the touch's own clock (system uptime), before any
    /// control receives it. Takes nothing from the controls.
    func onTouchBegan(_ report: @escaping (TimeInterval) -> Void) -> some View {
        background(TouchObserver(report: report).allowsHitTesting(false).accessibilityHidden(true))
    }
}

private struct TouchObserver: UIViewRepresentable {
    let report: (TimeInterval) -> Void

    func makeUIView(context: Context) -> Anchor { Anchor() }
    func updateUIView(_ view: Anchor, context: Context) { view.recognizer.report = report }
    static func dismantleUIView(_ view: Anchor, coordinator: ()) { view.recognizer.view?.removeGestureRecognizer(view.recognizer) }

    /// Finds the window; the recognizer lives there while this view does.
    final class Anchor: UIView {
        let recognizer = Recognizer()

        override func didMoveToWindow() {
            super.didMoveToWindow()
            guard recognizer.view !== window else { return }
            recognizer.view?.removeGestureRecognizer(recognizer)
            window?.addGestureRecognizer(recognizer)
        }
    }

    final class Recognizer: UIGestureRecognizer, UIGestureRecognizerDelegate {
        var report: (TimeInterval) -> Void = { _ in }

        init() {
            super.init(target: nil, action: nil)
            cancelsTouchesInView = false
            delaysTouchesEnded = false
            delegate = self
        }

        /// Asked for every touch as it comes down; declining it leaves the touch to the controls alone.
        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
            report(touch.timestamp)
            return false
        }
    }
}
