package com.rubleuskia.foreignlanguagelearner.core

import org.junit.jupiter.api.DynamicTest

/**
 * One JUnit dynamic test per sub-case of an iOS test that loops over inputs, so the report names the input that
 * failed while the iOS test name stays the prefix.
 */
object TestCases {
    fun <T> of(
        test: String,
        inputs: Iterable<T>,
        label: (T) -> String = { it.toString() },
        body: (T) -> Unit,
    ): List<DynamicTest> = inputs.map { input ->
        DynamicTest.dynamicTest(
            "$test[${shown(label(input))}]",
        ) { body(input) }
    }

    fun named(test: String, vararg steps: Pair<String, () -> Unit>): List<DynamicTest> =
        steps.map { (label, body) -> DynamicTest.dynamicTest("$test[${shown(label)}]") { body() } }

    private fun shown(label: String): String = label.replace("\r", "\\r").replace("\n", "\\n").ifEmpty { "empty" }
}
