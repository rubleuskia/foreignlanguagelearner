package com.rubleuskia.foreignlanguagelearner.core.context

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** LIVE-02: the marks of the model are neither on the screen nor in the saved note. The cases of `MarkdownTextTests.swift`. */
class MarkdownTextTests {
    @Test
    fun marksAreTakenOff() {
        val cases = mapOf(
            "Здесь **na świecie**, а *w świecie nauki* — нет." to "Здесь na świecie, а w świecie nauki — нет.",
            "***Важно***: __форма__ и _падеж_, `na` + ``Ms.``" to "Важно: форма и падеж, na + Ms.",
            "## Почему\n\n- *na* + место\n* **w** + страна\n  + ещё\n1. Первое" to
                "Почему\n\n• na + место\n• w + страна\n  • ещё\n1. Первое",
            "> Цитата\n---\n```text\nna świecie\n```\n~~нет~~" to "Цитата\nna świecie\nнет",
            "**Форма *biernik* здесь**" to "Форма biernik здесь",
            "Смотрите [словарь](https://example.com/a_b)." to "Смотрите словарь.",
            "Один\n\n\n\nДва  " to "Один\n\nДва",
            "---" to "",
        )
        for ((marked, plain) in cases) assertEquals(plain, MarkdownText.plain(marked))
    }

    @Test
    fun ordinaryTextStays() {
        val texts = listOf(
            "Неверно: *w świecie, *na świat.",
            "2 * 3 * 4 = 24",
            "snake_case_name и __init",
            "Конец (na + Ms.) — «да»?",
            "a - b\n\nc [1] (2)",
        )
        for (text in texts) assertEquals(text, MarkdownText.plain(text))
    }
}
