import Foundation

/// The model marks words with Markdown now and then, although it is asked for plain text.
enum MarkdownText {
    /// `text` without the marks, line by line. A lone asterisk stays: linguists put it before a wrong form (*w świecie).
    static func plain(_ text: String) -> String {
        var lines: [String] = []
        for line in text.replacingOccurrences(of: "\r\n", with: "\n").components(separatedBy: "\n") {
            guard line.range(of: #"^\s*(```.*|([-*_])\s*(\2\s*){2,})$"#, options: .regularExpression) == nil else { continue }
            lines.append(marks.reduce(line) { $0.replacingOccurrences(of: $1.pattern, with: $1.replacement, options: .regularExpression) })
        }
        return lines.joined(separator: "\n")
            .replacingOccurrences(of: "\n{3,}", with: "\n\n", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// In this order: first what starts a line, then what surrounds words, the longer marks before the shorter ones.
    private static let marks: [(pattern: String, replacement: String)] = [
        (#"^\s{0,3}(>\s?)+"#, ""),
        (#"^\s{0,3}#{1,6}\s+"#, ""),
        (#"^(\s*)[-*+]\s+"#, "$1• "),
        (#"`+([^`]+)`+"#, "$1"),
        (#"\[([^\[\]]+)\]\(https?://[^()\s]*\)"#, "$1"),
        (#"\*\*\*(?=\S)(.+?)(?<=\S)\*\*\*"#, "$1"),
        (#"\*\*(?=\S)(.+?)(?<=\S)\*\*"#, "$1"),
        (#"(?<![\p{L}\p{N}_])__(?=\S)(.+?)(?<=\S)__(?![\p{L}\p{N}_])"#, "$1"),
        (#"~~(?=\S)(.+?)(?<=\S)~~"#, "$1"),
        (#"(?<![\p{L}\p{N}*])\*(?=[^\s*])([^*]*?)(?<=[^\s*])\*(?![\p{L}\p{N}*])"#, "$1"),
        (#"(?<![\p{L}\p{N}_])_(?=[^\s_])([^_]*?)(?<=[^\s_])_(?![\p{L}\p{N}_])"#, "$1"),
    ]
}
