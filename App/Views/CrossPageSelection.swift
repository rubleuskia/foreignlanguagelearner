import UIKit

/// Selection belongs to the chapter, not to any one page's text view.
struct CrossPageSelection {
    enum Endpoint { case start, end }
    private(set) var range: NSRange
    private var anchor: Int

    init(range: NSRange) { self.range = range; anchor = range.location }

    mutating func beginDragging(_ endpoint: Endpoint) {
        anchor = endpoint == .start ? NSMaxRange(range) : range.location
    }

    mutating func extend(to offset: Int, text: String, language: String) {
        let length = (text as NSString).length
        let target = min(max(0, offset), length)
        let lower = min(anchor, target)
        let upper = max(anchor, target)
        guard upper > lower else { return }
        // Only tokenize near the moving handle, never the entire selected
        // chapter on every drag frame. The fixed anchor is already a word edge.
        let word = Self.word(at: target > anchor ? target - 1 : target, text: text, language: language)
        let edge = target > anchor ? NSMaxRange(word) : word.location
        range = NSRange(location: min(anchor, edge), length: abs(edge - anchor))
    }

    static func word(at offset: Int, text: String, language: String) -> NSRange {
        let source = text as NSString
        guard source.length > 0 else { return NSRange(location: 0, length: 0) }
        let point = min(max(0, offset), source.length - 1)
        let window = source.rangeOfComposedCharacterSequences(for:
            NSRange(location: max(0, point - 256), length: min(source.length, point + 257) - max(0, point - 256)))
        let snippet = source.substring(with: window)
        let character = (snippet as NSString).rangeOfComposedCharacterSequence(at: point - window.location)
        let word = WordSelectionExpander.expandedRange(in: snippet, selection: character, language: language)
        return NSRange(location: word.location + window.location, length: word.length)
    }

    /// A word must contain a letter or digit: whitespace, line ends and bare
    /// punctuation between paragraphs never start a selection.
    static func isWord(_ range: NSRange, text: String) -> Bool {
        let source = text as NSString
        guard range.location != NSNotFound, range.length > 0, NSMaxRange(range) <= source.length else { return false }
        return source.substring(with: range).rangeOfCharacter(from: .alphanumerics) != nil
    }

    /// Tap rules for phrase building: the first tap selects a word; a tap on a
    /// neighbouring word extends the selection; a tap on its first or last word
    /// shrinks it (tapping the only word clears it); a tap on any other word
    /// starts a new selection there. `nil` means "no selection".
    static func tapped(current: NSRange?, word: NSRange, text: String) -> NSRange? {
        let source = text as NSString
        guard let current, current.length > 0, NSMaxRange(current) <= source.length else { return word }
        func isAlphanumeric(_ index: Int) -> Bool {
            (CharacterSet.alphanumerics as NSCharacterSet).characterIsMember(source.character(at: index))
        }
        if NSIntersectionRange(current, word).length > 0 {
            if word.location <= current.location, NSMaxRange(word) >= NSMaxRange(current) { return nil }
            if word.location <= current.location {
                var start = NSMaxRange(word)
                while start < NSMaxRange(current), !isAlphanumeric(start) { start += 1 }
                return start < NSMaxRange(current) ? NSRange(location: start, length: NSMaxRange(current) - start) : nil
            }
            if NSMaxRange(word) >= NSMaxRange(current) {
                var end = word.location
                while end > current.location, !isAlphanumeric(end - 1) { end -= 1 }
                return end > current.location ? NSRange(location: current.location, length: end - current.location) : nil
            }
            return word
        }
        let gap = word.location >= NSMaxRange(current)
            ? NSRange(location: NSMaxRange(current), length: word.location - NSMaxRange(current))
            : NSRange(location: NSMaxRange(word), length: max(0, current.location - NSMaxRange(word)))
        let between = source.substring(with: gap)
        let adjacent = gap.length <= 12 && between.rangeOfCharacter(from: .alphanumerics) == nil
            && between.rangeOfCharacter(from: .newlines) == nil
        return adjacent ? NSUnionRange(current, word) : word
    }

    /// The word before or after `range` in the same sentence, over the spaces, punctuation and line breaks between them.
    static func neighbour(of range: NSRange, forward: Bool, within sentence: NSRange, text: String,
                          language: String) -> ReaderNeighbour? {
        let source = text as NSString
        let limit = min(NSMaxRange(sentence), source.length)
        var probe = forward ? NSMaxRange(range) : range.location - 1
        while probe >= sentence.location, probe < limit,
              !(CharacterSet.alphanumerics as NSCharacterSet).characterIsMember(source.character(at: probe)) {
            probe += forward ? 1 : -1
        }
        guard probe >= sentence.location, probe < limit else { return nil }
        let word = word(at: probe, text: text, language: language)
        guard isWord(word, text: text), NSIntersectionRange(word, range).length == 0 else { return nil }
        return ReaderNeighbour(text: source.substring(with: word), extended: NSUnionRange(range, word))
    }
}

enum ReaderTextHit {
    /// Character offset of the glyph under `point`, or `nil` when the point is
    /// in a margin, after a line end or between paragraphs.
    @MainActor static func offset(at point: CGPoint, in view: UITextView) -> Int? {
        let container = CGPoint(x: point.x - view.textContainerInset.left, y: point.y - view.textContainerInset.top)
        let manager = view.layoutManager
        guard manager.numberOfGlyphs > 0 else { return nil }
        let glyph = manager.glyphIndex(for: container, in: view.textContainer)
        guard glyph < manager.numberOfGlyphs else { return nil }
        let rect = manager.boundingRect(forGlyphRange: NSRange(location: glyph, length: 1), in: view.textContainer)
        // A few points of slack for a fingertip, far less than a paragraph gap.
        guard rect.insetBy(dx: -6, dy: -6).contains(container) else { return nil }
        return manager.characterIndexForGlyph(at: glyph)
    }

    /// Reading selections stay visible on the warm dark page as well as on paper.
    static let selectionColor = Theme.UI.selection
    static let handleColor = Theme.UI.accent
}

@MainActor final class BookSelectionOverlay: UIView {
    final class Handle: UIView {
        var adjust: ((Int) -> Void)?
        override func accessibilityIncrement() { adjust?(1) }
        override func accessibilityDecrement() { adjust?(-1) }
        override func draw(_ rect: CGRect) {
            ReaderTextHit.handleColor.resolvedColor(with: traitCollection).setFill()
            UIBezierPath(roundedRect: CGRect(x: 20, y: 3, width: 3, height: 27), cornerRadius: 1.5).fill()
            UIBezierPath(ovalIn: CGRect(x: 15, y: 27, width: 13, height: 13)).fill()
        }
    }
    let startHandle = Handle()
    let endHandle = Handle()
    var rectangles: [CGRect] = [] { didSet { setNeedsDisplay() } }
    var active = false {
        didSet { startHandle.isHidden = !active; endHandle.isHidden = !active; setNeedsDisplay() }
    }

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .clear
        isOpaque = false
        for (handle, name, identifier) in [(startHandle, "Selection start", "reader.selection.start"),
                                          (endHandle, "Selection end", "reader.selection.end")] {
            handle.backgroundColor = .clear
            handle.isOpaque = false
            handle.contentMode = .redraw
            handle.isAccessibilityElement = true
            handle.accessibilityLabel = AppLanguage.text(name)
            handle.accessibilityIdentifier = identifier
            handle.accessibilityTraits = .adjustable
            addSubview(handle)
        }
        active = false
        startHandle.isHidden = true; endHandle.isHidden = true
        registerForTraitChanges([UITraitUserInterfaceStyle.self]) { (view: BookSelectionOverlay, _) in
            view.setNeedsDisplay(); view.startHandle.setNeedsDisplay(); view.endHandle.setNeedsDisplay()
        }
    }
    required init?(coder: NSCoder) { fatalError("init(coder:) is unsupported") }
    override func hitTest(_ point: CGPoint, with event: UIEvent?) -> UIView? {
        guard active else { return nil }
        for handle in [startHandle, endHandle] where handle.frame.insetBy(dx: -8, dy: -8).contains(point) {
            return handle
        }
        return nil
    }
    override func draw(_ rect: CGRect) {
        guard active else { return }
        ReaderTextHit.selectionColor.resolvedColor(with: traitCollection).setFill()
        for rectangle in rectangles { UIBezierPath(rect: rectangle).fill() }
    }
}

/// Paged-mode selection. Selecting is separate from acting: a tap selects a
/// word, taps on neighbouring words or the handles shape a phrase, and the
/// reader's selection dock offers the actions. Page turns stay on swipes and
/// the footer buttons; the pager has no tap-to-turn zones to conflict with.
@MainActor final class BookSelectionController: NSObject, UIGestureRecognizerDelegate {
    weak var host: StableBookPager.Coordinator?
    let overlay = BookSelectionOverlay()
    private(set) var selection: CrossPageSelection?
    private(set) var isDragging = false
    private var finger = CGPoint.zero
    private var edgeTimer: Timer?
    private var edgeEntered: Date?
    private var edgeDirection = 0
    private var longPress: UILongPressGestureRecognizer?
    private var tap: UITapGestureRecognizer?
    private var reported: NSRange?

    init(host: StableBookPager.Coordinator, view: UIView) {
        self.host = host
        super.init()
        overlay.frame = view.bounds
        overlay.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(overlay)
        let press = UILongPressGestureRecognizer(target: self, action: #selector(beginSelection(_:)))
        press.minimumPressDuration = 0.45
        press.delegate = self
        view.addGestureRecognizer(press)
        longPress = press
        let tap = UITapGestureRecognizer(target: self, action: #selector(tapText(_:)))
        tap.cancelsTouchesInView = false
        tap.delegate = self
        tap.require(toFail: press)
        view.addGestureRecognizer(tap)
        self.tap = tap
        for handle in [overlay.startHandle, overlay.endHandle] {
            handle.addGestureRecognizer(UIPanGestureRecognizer(target: self, action: #selector(dragHandle(_:))))
            // A handle covers part of the first or last word: a tap on it still
            // means "this word", so shrinking the phrase works there too.
            handle.addGestureRecognizer(UITapGestureRecognizer(target: self, action: #selector(tapHandle(_:))))
        }
        overlay.startHandle.adjust = { [weak self] delta in self?.adjust(.start, delta: delta) }
        overlay.endHandle.adjust = { [weak self] delta in self?.adjust(.end, delta: delta) }
    }

    func configure(_ page: StableBookPager.Page) {
        page.textView.isSelectable = false
        let previous = page.textView.didLayout
        page.textView.didLayout = { [weak self] in previous?(); self?.refresh() }
    }

    private var text: String { host?.parent.selectionDisplayText ?? "" }
    private var language: String { currentPage?.textCoordinator.parent.wordStyleLanguage ?? "" }
    private var currentPage: StableBookPager.Page? {
        guard let host else { return nil }
        return host.cached[host.visible]
    }
    private var pageRange: NSRange? {
        guard let host, host.parent.pageRanges.indices.contains(host.visible) else { return nil }
        return host.parent.pageRanges[host.visible]
    }

    private func offset(at point: CGPoint) -> Int? {
        guard let page = currentPage, let range = pageRange else { return nil }
        let local = overlay.convert(point, to: page.textView)
        guard let position = page.textView.closestPosition(to: local) else { return nil }
        return range.location + page.textView.offset(from: page.textView.beginningOfDocument, to: position)
    }

    /// The word under the finger, or `nil` for margins, blank lines and punctuation.
    private func word(at point: CGPoint) -> NSRange? {
        guard let page = currentPage, let range = pageRange, !text.isEmpty,
              let local = ReaderTextHit.offset(at: overlay.convert(point, to: page.textView), in: page.textView)
        else { return nil }
        let word = CrossPageSelection.word(at: range.location + local, text: text, language: language)
        return CrossPageSelection.isWord(word, text: text) ? word : nil
    }

    func select(_ range: NSRange) {
        let began = selection == nil
        selection = CrossPageSelection(range: range)
        if began {
            currentPage?.textCoordinator.parent.onSelectionBegan()
            host?.parent.onManualStart()
        }
        refresh()
        report()
    }

    @objc private func beginSelection(_ gesture: UILongPressGestureRecognizer) {
        switch gesture.state {
        case .began:
            guard let word = word(at: gesture.location(in: overlay)) else { return }
            select(word)
        default: break
        }
    }

    @objc private func tapText(_ gesture: UITapGestureRecognizer) {
        guard gesture.state == .ended, host?.transitioning == false else { return }
        guard let word = word(at: gesture.location(in: overlay)) else { clear(); return }
        if let next = CrossPageSelection.tapped(current: selection?.range, word: word, text: text) { select(next) }
        else { clear() }
    }

    @objc private func tapHandle(_ gesture: UITapGestureRecognizer) {
        guard gesture.state == .ended, host?.transitioning == false,
              let word = word(at: gesture.location(in: overlay)) else { return }
        if let next = CrossPageSelection.tapped(current: selection?.range, word: word, text: text) { select(next) }
        else { clear() }
    }

    func invalidate() {
        clear(report: false)
        if let longPress { longPress.view?.removeGestureRecognizer(longPress) }
        if let tap { tap.view?.removeGestureRecognizer(tap) }
        longPress = nil; tap = nil
        for handle in [overlay.startHandle, overlay.endHandle] {
            for recognizer in handle.gestureRecognizers ?? [] { handle.removeGestureRecognizer(recognizer) }
            handle.adjust = nil
        }
        overlay.removeFromSuperview()
    }

    func clear(report shouldReport: Bool = true) {
        guard selection != nil || isDragging || overlay.active else { return }
        edgeTimer?.invalidate(); edgeTimer = nil
        edgeEntered = nil; edgeDirection = 0
        selection = nil; isDragging = false
        overlay.active = false
        overlay.rectangles = []
        if shouldReport { report() }
    }

    /// SwiftUI state changes are deferred: `clear()` can run inside a view update.
    private func report() {
        let range = selection?.range
        guard range != reported else { return }
        reported = range
        DispatchQueue.main.async { [weak host] in host?.parent.onSelectionChange?(range) }
    }

    @objc private func dragHandle(_ gesture: UIPanGestureRecognizer) {
        guard selection != nil else { return }
        finger = gesture.location(in: overlay)
        switch gesture.state {
        case .began:
            isDragging = true
            selection?.beginDragging(gesture.view === overlay.startHandle ? .start : .end)
            let timer = Timer(timeInterval: 0.1, repeats: true) { [weak self] _ in
                MainActor.assumeIsolated { self?.checkEdge() }
            }
            edgeTimer = timer
            RunLoop.main.add(timer, forMode: .common)
            fallthrough
        case .changed:
            if host?.transitioning == false, let value = offset(at: finger) {
                selection?.extend(to: value, text: text, language: language)
                refresh()
            }
            checkEdge()
        case .ended, .cancelled, .failed:
            isDragging = false
            edgeTimer?.invalidate(); edgeTimer = nil
            edgeEntered = nil; edgeDirection = 0
            refresh()
            report()
            host?.update()
        default: break
        }
    }

    private func checkEdge() {
        guard isDragging, let host, !host.transitioning else { return }
        let direction = finger.x < 30 ? -1 : (finger.x > overlay.bounds.width - 30 ? 1 : 0)
        if direction != edgeDirection {
            edgeDirection = direction
            edgeEntered = direction == 0 ? nil : Date()
        }
        guard direction != 0, let entered = edgeEntered, Date().timeIntervalSince(entered) >= 0.55 else { return }
        edgeEntered = Date()
        host.turnForSelection(to: host.visible + direction) { [weak self] in
            guard let self else { return }
            if let value = self.offset(at: self.finger) {
                self.selection?.extend(to: value, text: self.text, language: self.language)
            }
            self.refresh()
            if !self.isDragging { self.report() }
        }
    }

    func refresh() {
        guard let selection, let page = currentPage, let visibleRange = pageRange,
              host?.transitioning == false else { return }
        overlay.superview?.bringSubviewToFront(overlay)
        let intersection = NSIntersectionRange(selection.range, visibleRange)
        let view = page.textView
        overlay.active = true
        if intersection.length > 0,
           let start = view.position(from: view.beginningOfDocument, offset: intersection.location - visibleRange.location),
           let end = view.position(from: start, offset: intersection.length),
           let range = view.textRange(from: start, to: end) {
            overlay.rectangles = view.selectionRects(for: range).map { view.convert($0.rect, to: overlay) }
        } else { overlay.rectangles = [] }
        for (handle, value, isEnd) in [(overlay.startHandle, selection.range.location, false),
                                      (overlay.endHandle, NSMaxRange(selection.range), true)] {
            let local = min(max(0, value - visibleRange.location), visibleRange.length)
            guard let position = view.position(from: view.beginningOfDocument, offset: local) else { continue }
            let caret = view.convert(view.caretRect(for: position), to: overlay)
            let x = min(max(22, caret.minX), max(22, overlay.bounds.width - 22))
            let y = min(max(22, isEnd ? caret.maxY : caret.minY), max(22, overlay.bounds.height - 22))
            handle.frame = CGRect(x: x - 22, y: y - 22, width: 44, height: 44)
            handle.setNeedsDisplay()
        }
        let source = text as NSString
        let excerpt = source.rangeOfComposedCharacterSequences(for:
            NSRange(location: selection.range.location, length: min(160, selection.range.length)))
        let value = source.substring(with: excerpt)
        overlay.startHandle.accessibilityValue = value
        overlay.endHandle.accessibilityValue = value
    }

    private func adjust(_ endpoint: CrossPageSelection.Endpoint, delta: Int) {
        guard var selection, let host else { return }
        selection.beginDragging(endpoint)
        let value = endpoint == .start ? selection.range.location : NSMaxRange(selection.range)
        let source = text as NSString
        var probe = delta > 0 ? value : value - 1
        while probe >= 0, probe < source.length,
              (CharacterSet.whitespacesAndNewlines as NSCharacterSet).characterIsMember(source.character(at: probe)) {
            probe += delta
        }
        let word = CrossPageSelection.word(at: probe, text: text, language: language)
        selection.extend(to: delta > 0 ? NSMaxRange(word) : word.location, text: text, language: language)
        self.selection = selection
        report()
        let destination = BookTextPagination.page(containing: min((text as NSString).length - 1,
            endpoint == .start ? selection.range.location : NSMaxRange(selection.range) - 1), ranges: host.parent.pageRanges)
        if destination != host.visible { host.turnForSelection(to: destination) { [weak self] in self?.refresh() } }
        else { refresh() }
    }

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
        !(touch.view is BookSelectionOverlay.Handle)
    }
}
