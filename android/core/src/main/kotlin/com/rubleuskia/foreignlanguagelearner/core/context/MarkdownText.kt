package com.rubleuskia.foreignlanguagelearner.core.context

import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText

/** The model marks words with Markdown now and then, although it is asked for plain text (`MarkdownText.swift`). */
object MarkdownText {
    private val dropped = Regex("""^\s*(```.*|([-*_])\s*(\2\s*){2,})$""")
    private val blankLines = Regex("\n{3,}")

    /** In this order: first what starts a line, then what surrounds words, the longer marks before the shorter ones. */
    private val marks = listOf(
        """^\s{0,3}(>\s?)+""" to "",
        """^\s{0,3}#{1,6}\s+""" to "",
        """^(\s*)[-*+]\s+""" to "$1• ",
        """`+([^`]+)`+""" to "$1",
        """\[([^\[\]]+)\]\(https?://[^()\s]*\)""" to "$1",
        """\*\*\*(?=\S)(.+?)(?<=\S)\*\*\*""" to "$1",
        """\*\*(?=\S)(.+?)(?<=\S)\*\*""" to "$1",
        """(?<![\p{L}\p{N}_])__(?=\S)(.+?)(?<=\S)__(?![\p{L}\p{N}_])""" to "$1",
        """~~(?=\S)(.+?)(?<=\S)~~""" to "$1",
        """(?<![\p{L}\p{N}*])\*(?=[^\s*])([^*]*?)(?<=[^\s*])\*(?![\p{L}\p{N}*])""" to "$1",
        """(?<![\p{L}\p{N}_])_(?=[^\s_])([^_]*?)(?<=[^\s_])_(?![\p{L}\p{N}_])""" to "$1",
    ).map { (pattern, replacement) -> Regex(pattern) to replacement }

    /**
     * [text] without the marks, line by line. A lone asterisk stays: linguists put it before a wrong form (*w świecie).
     */
    fun plain(text: String): String {
        val lines = text.replace("\r\n", "\n").split("\n").filterNot(dropped::containsMatchIn).map { line ->
            marks.fold(line) { current, (mark, replacement) -> mark.replace(current, replacement) }
        }
        return SwiftText.trimWhitespaceAndNewlines(lines.joinToString("\n").replace(blankLines, "\n\n"))
    }
}
