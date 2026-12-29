import Foundation

/// The catalog names a chapter "21. Daniel Defoe, Robinson Crusoe, Parę dni na lądzie". The number, the author and the title of
/// the book are already on the screen, so only what tells one chapter from another is shown.
enum CatalogChapterNames {
    static func short(_ names: [String], title: String, author: String) -> [String] {
        // Above 100 tracks a chapter joins several names with " / ".
        guard !names.isEmpty, !names.contains(where: { $0.contains(" / ") }) else { return names }
        var values = names.map { $0.split(whereSeparator: \.isWhitespace).joined(separator: " ") }
        let numbered = values.map { $0.replacing(#/^\d+\. /#, with: "") }
        if zip(values, numbered).allSatisfy({ $0 != $1 }) { values = numbered }
        for prefix in [author, title] where !prefix.isEmpty {
            values = values.map { $0.hasPrefix(prefix + ", ") ? String($0.dropFirst(prefix.count + 2)) : $0 }
        }
        if values.count == 1 { return values[0].hasSuffix(", " + title) ? [title] : values }
        // What all the names begin with: another spelling of the author, a series, a volume.
        while let common = values[0].firstRange(of: ", ").map({ values[0][..<$0.upperBound] }),
              values.allSatisfy({ $0.hasPrefix(common) && $0.count > common.count }) {
            let length = common.count
            values = values.map { String($0.dropFirst(length)) }
        }
        return values
    }

    /// "3. Jezioro łez"; a chapter that is named by its number alone stays a number.
    static func numbered(_ names: [String]) -> [String] {
        names.enumerated().map { index, name in name == "\(index + 1)" ? name : "\(index + 1). \(name)" }
    }
}
