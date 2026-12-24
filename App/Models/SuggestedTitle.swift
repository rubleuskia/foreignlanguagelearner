/// A title field filled from the chosen file. The suggestion follows the file until the person types a title.
struct SuggestedTitle: Equatable {
    var text = ""
    private var suggestion = ""

    init(text: String = "", suggestion: String = "") { self.text = text; self.suggestion = suggestion }

    mutating func suggest(_ title: String) {
        if text.isEmpty || text == suggestion { text = title }
        suggestion = title
    }
}
