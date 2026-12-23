package com.rubleuskia.foreignlanguagelearner.core.settings

import com.rubleuskia.foreignlanguagelearner.core.TestCases
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.TestFactory

/** The resolution half of the iOS interface-language tests; the Polish string coverage check belongs to the app resources. */
class InterfaceLanguageTests {
    @TestFactory
    fun testResolvedKeepsSupportedLanguagesAndFallsBackToRussian() = TestCases.of(
        "testResolvedKeepsSupportedLanguagesAndFallsBackToRussian",
        listOf("ru" to "ru", "en" to "en", "pl" to "pl", "de" to "ru", null to "ru"),
        label = { "${it.first ?: "nil"} -> ${it.second}" },
    ) { (value, expected) ->
        assertEquals(expected, AppLanguage.resolved(value))
    }
}
