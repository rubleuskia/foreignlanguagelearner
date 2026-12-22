package com.rubleuskia.foreignlanguagelearner.core.fixtures

import java.io.File

/** The golden files under `Tests/Fixtures/`, written by the iOS test `FixtureExportTests`. */
object Fixtures {
    private val directory: File by lazy {
        val path = checkNotNull(
            System.getProperty("fixtures.dir"),
        ) { "Run the tests through Gradle: fixtures.dir is unset." }
        File(path).also { check(it.isDirectory) { "Shared fixtures are missing at $path." } }
    }

    /** False until `FixtureExportTests.swift` has written the files; the golden tests are then skipped, not failed. */
    val available: Boolean get() = runCatching { directory.listFiles()?.isNotEmpty() == true }.getOrDefault(false)

    fun file(path: String): File = File(directory, path).also { check(it.isFile) { "Fixture $path is missing." } }

    fun bytes(path: String): ByteArray = file(path).readBytes()

    fun text(path: String): String = file(path).readText()
}
