package com.rubleuskia.foreignlanguagelearner.core.book

/**
 * Chapter names of the catalog (`CatalogChapterNames` on iOS). The catalog names a chapter "21. Daniel Defoe, Robinson
 * Crusoe, Parę dni na lądzie". The number, the author and the title of the book are already on the screen, so only what
 * tells one chapter from another is shown.
 */
object CatalogChapterNames {
    private const val SEPARATOR = ", "
    private val whitespace = Regex("""\s+""")
    private val number = Regex("""^\d+\. """)

    fun short(names: List<String>, title: String, author: String): List<String> {
        // Above 100 tracks a chapter joins several names with " / ".
        if (names.isEmpty() || names.any { " / " in it }) return names
        var values = names.map { it.trim().replace(whitespace, " ") }
        if (values.all(number::containsMatchIn)) values = values.map { it.replace(number, "") }
        for (prefix in listOf(author, title).filter(String::isNotEmpty)) {
            values = values.map { it.removePrefix(prefix + SEPARATOR) }
        }
        return if (values.size == 1) {
            if (values.single().endsWith(SEPARATOR + title)) listOf(title) else values
        } else {
            withoutCommonBeginning(values)
        }
    }

    /** What all the names begin with: another spelling of the author, a series, a volume. */
    private fun withoutCommonBeginning(names: List<String>): List<String> {
        var values = names
        while (true) {
            val end = values.first().indexOf(SEPARATOR)
            if (end < 0) return values
            val common = values.first().take(end + SEPARATOR.length)
            if (!values.all { it.startsWith(common) && it.length > common.length }) return values
            values = values.map { it.drop(common.length) }
        }
    }

    /** "3. Jezioro łez"; a chapter that is named by its number alone stays a number. */
    fun numbered(names: List<String>): List<String> =
        names.mapIndexed { index, name -> if (name == "${index + 1}") name else "${index + 1}. $name" }
}
