import SwiftUI
import UIKit

/// Retains native page controllers across gestures. Playback/style updates wait
/// until a transition finishes; page content is never replaced mid-swipe.
struct StableBookPager: UIViewControllerRepresentable {
    @Environment(\.colorScheme) private var colorScheme
    struct Revision: Equatable {
        let active: Int?
        let words: Int
        let index: ObjectIdentifier?
        let follow: Int
        let following: Bool
        let underline: Bool
        var translations: Int = 0
        /// "Audio first": the document offset the narrator has reached.
        var reveal: Int? = nil
    }

    let count: Int
    let selection: Int
    let revision: Revision
    let makePage: (Int) -> TranscriptTextView
    let onManualStart: () -> Void
    let onSelection: (Int) -> Void
    var allowManualTurn: () -> Bool = { true }
    var selectionDocument: TranscriptDocument? = nil
    var pageRanges: [NSRange] = []
    var selectionDisplayText = ""
    /// Reports the selected range in `selectionDisplayText` offsets, or `nil` when cleared.
    var onSelectionChange: ((NSRange?) -> Void)? = nil
    /// Incremented by the reader to clear the selection (dock close, action done).
    var selectionClearGeneration = 0
    /// The selection the reader's card asks for.
    var selectionRequest: ReaderSelectionRequest? = nil

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIViewController(context: Context) -> UIPageViewController {
        let controller = UIPageViewController(transitionStyle: .scroll, navigationOrientation: .horizontal)
        controller.view.backgroundColor = Theme.UI.background
        controller.overrideUserInterfaceStyle = colorScheme == .dark ? .dark : .light
        controller.view.clipsToBounds = true
        controller.dataSource = context.coordinator
        controller.delegate = context.coordinator
        context.coordinator.controller = controller
        context.coordinator.showInitialPage()
        // Let this recognizer consume blocked horizontal swipes before the pager moves.
        let gate = UIPanGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.blockedSwipe(_:)))
        gate.delegate = context.coordinator
        controller.view.addGestureRecognizer(gate)
        for scroll in controller.view.subviews.compactMap({ $0 as? UIScrollView }) {
            scroll.panGestureRecognizer.require(toFail: gate)
        }
        if selectionDocument != nil {
            let selection = BookSelectionController(host: context.coordinator, view: controller.view)
            context.coordinator.selectionController = selection
            for page in context.coordinator.cached.values { selection.configure(page) }
        }
        return controller
    }

    func updateUIViewController(_ controller: UIPageViewController, context: Context) {
        controller.overrideUserInterfaceStyle = colorScheme == .dark ? .dark : .light
        context.coordinator.parent = self
        context.coordinator.update()
    }

    static func dismantleUIViewController(_ controller: UIPageViewController, coordinator: Coordinator) {
        controller.delegate = nil
        controller.dataSource = nil
        coordinator.controller = nil
        coordinator.selectionController?.invalidate()
    }

    final class Page: UIViewController {
        let index: Int
        var revision: Revision
        let textCoordinator: TranscriptTextView.Coordinator
        let textView: TranscriptTextView.LayoutAwareTextView

        init(index: Int, revision: Revision, content: TranscriptTextView) {
            self.index = index
            self.revision = revision
            textCoordinator = TranscriptTextView.Coordinator(content)
            textView = content.makeConfiguredTextView(coordinator: textCoordinator)
            super.init(nibName: nil, bundle: nil)
            view = textView
            view.backgroundColor = Theme.UI.background
            view.clipsToBounds = true
        }
        @MainActor required dynamic init?(coder: NSCoder) { fatalError("init(coder:) is unsupported") }

        func update(_ content: TranscriptTextView) {
            textCoordinator.parent = content
            textCoordinator.apply(to: textView)
        }
    }

    final class Coordinator: NSObject, UIPageViewControllerDataSource, UIPageViewControllerDelegate, UIGestureRecognizerDelegate {
        var parent: StableBookPager
        weak var controller: UIPageViewController?
        private(set) var cached: [Int: Page] = [:]
        private(set) var visible = 0
        private(set) var transitioning = false
        private var interactive = false
        private var appliedClearGeneration: Int
        private var appliedRequest: ReaderSelectionRequest?
        var selectionController: BookSelectionController?

        init(_ parent: StableBookPager) {
            self.parent = parent
            appliedClearGeneration = parent.selectionClearGeneration
            appliedRequest = parent.selectionRequest
        }

        @objc func blockedSwipe(_ gesture: UIPanGestureRecognizer) {}

        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
            !(touch.view is BookSelectionOverlay.Handle) && !(touch.view is UIControl)
        }

        func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
            guard let pan = gestureRecognizer as? UIPanGestureRecognizer else { return false }
            let velocity = pan.velocity(in: pan.view)
            guard abs(velocity.x) > abs(velocity.y) else { return false }
            return !parent.allowManualTurn()
        }

        func page(_ index: Int) -> Page? {
            guard (0..<parent.count).contains(index) else { return nil }
            if let page = cached[index] { return page }
            let page = Page(index: index, revision: parent.revision, content: parent.makePage(index))
            cached[index] = page
            selectionController?.configure(page)
            return page
        }

        func showInitialPage() {
            guard let first = page(parent.selection) else { return }
            visible = first.index
            controller?.setViewControllers([first], direction: .forward, animated: false)
            prepareNeighbors()
        }

        func update() {
            if parent.selectionClearGeneration != appliedClearGeneration {
                appliedClearGeneration = parent.selectionClearGeneration
                selectionController?.clear()
            }
            if parent.selectionRequest != appliedRequest {
                appliedRequest = parent.selectionRequest
                if let range = appliedRequest?.range { selectionController?.select(range) }
            }
            guard !transitioning, selectionController?.isDragging != true, let controller else { return }
            if parent.revision.following { selectionController?.clear() }
            refreshContent()
            guard parent.selection != visible, let target = page(parent.selection) else { return }
            transitioning = true
            let direction: UIPageViewController.NavigationDirection = target.index > visible ? .forward : .reverse
            controller.setViewControllers([target], direction: direction,
                animated: !UIAccessibility.isReduceMotionEnabled && controller.view.window != nil) { [weak self] _ in
                    guard let self else { return }
                    self.visible = target.index
                    self.transitioning = false
                    self.prepareNeighbors()
                    self.selectionController?.refresh()
                    // Coalesce audio jumps received during the animation to the latest target.
                    self.update()
                }
        }

        func turnForSelection(to index: Int, completion: @escaping () -> Void) {
            guard !transitioning, index != visible, let controller, let target = page(index) else { return }
            guard parent.allowManualTurn() else { return }
            transitioning = true
            controller.setViewControllers([target], direction: index > visible ? .forward : .reverse,
                animated: !UIAccessibility.isReduceMotionEnabled) { [weak self] _ in
                    guard let self else { return }
                    self.visible = index
                    self.transitioning = false
                    self.parent.onSelection(index)
                    self.prepareNeighbors()
                    completion()
                }
        }

        private func refreshContent() {
            for page in cached.values where page.revision != parent.revision {
                page.update(parent.makePage(page.index))
                page.revision = parent.revision
            }
        }

        private func prepareNeighbors() {
            guard !transitioning else { return }
            _ = page(visible - 1)
            _ = page(visible + 1)
            cached = cached.filter { abs($0.key - visible) <= 1 }
        }

        func pageViewController(_ pageViewController: UIPageViewController,
                                viewControllerBefore viewController: UIViewController) -> UIViewController? {
            guard let page = viewController as? Page else { return nil }
            return self.page(page.index - 1)
        }

        func pageViewController(_ pageViewController: UIPageViewController,
                                viewControllerAfter viewController: UIViewController) -> UIViewController? {
            guard let page = viewController as? Page else { return nil }
            return self.page(page.index + 1)
        }

        func pageViewController(_ pageViewController: UIPageViewController,
                                willTransitionTo pendingViewControllers: [UIViewController]) {
            transitioning = true
            interactive = true
            parent.onManualStart()
        }

        func pageViewController(_ pageViewController: UIPageViewController, didFinishAnimating finished: Bool,
                                previousViewControllers: [UIViewController], transitionCompleted completed: Bool) {
            guard interactive else { return }
            interactive = false
            transitioning = false
            if let current = pageViewController.viewControllers?.first as? Page { visible = current.index }
            // A cancelled gesture also reports the actual visible page, without
            // re-installing controllers or snapping back through a second animation.
            parent.onSelection(visible)
            prepareNeighbors()
            refreshContent()
            selectionController?.refresh()
        }
    }
}
