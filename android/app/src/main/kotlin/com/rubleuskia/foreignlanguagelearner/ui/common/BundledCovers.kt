package com.rubleuskia.foreignlanguagelearner.ui.common

import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.importing.BookCoverService

/** The six JPEGs of `App/Resources/Covers`, copied into `drawable-nodpi` by the app's Gradle build. */
object BundledCovers {
    private val resources = mapOf(
        "cover-books" to R.drawable.cover_books,
        "cover-white" to R.drawable.cover_white,
        "cover-leather" to R.drawable.cover_leather,
        "cover-dark" to R.drawable.cover_dark,
        "cover-ornate" to R.drawable.cover_ornate,
        "cover-yellow" to R.drawable.cover_yellow,
    )

    fun drawable(name: String): Int = resources[name] ?: resources.getValue(BookCoverService.bundled.first())

    fun label(name: String): Int = when (name) {
        "cover-white" -> R.string.lined_page
        "cover-leather" -> R.string.leather_binding
        "cover-dark" -> R.string.night_sky
        "cover-ornate" -> R.string.lattice_medallion
        "cover-yellow" -> R.string.sunrise
        else -> R.string.bookshelf
    }
}
