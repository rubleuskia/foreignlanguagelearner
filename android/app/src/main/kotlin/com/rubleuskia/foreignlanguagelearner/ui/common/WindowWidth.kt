package com.rubleuskia.foreignlanguagelearner.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** From this width the library shows the shelf beside the book page and the reader hosts the player beside the text. */
val WIDE_LAYOUT_MIN_WIDTH: Dp = 800.dp

/** Whether the window is at least [WIDE_LAYOUT_MIN_WIDTH] wide (the iPad split of the iOS app). */
@Composable
fun isWideWindow(): Boolean = LocalConfiguration.current.screenWidthDp.dp >= WIDE_LAYOUT_MIN_WIDTH

/**
 * Whether the library shows the shelf beside the book page: the window is at least [WIDE_LAYOUT_MIN_WIDTH] wide
 * and its height is not compact (under [COMPACT_HEIGHT_MAX], the Material 3 compact height class). A phone on its
 * side is wide enough but too low for two columns, so it keeps the single shelf.
 */
fun splitsLibrary(width: Dp, height: Dp): Boolean = width >= WIDE_LAYOUT_MIN_WIDTH && height >= COMPACT_HEIGHT_MAX

/** Whether the reader is wide enough for the "Two columns" parallel text mode (`docs/PARALLEL_TEXT.md` §1: 600 dp). */
@Composable
fun allowsParallelColumns(): Boolean = LocalConfiguration.current.screenWidthDp.dp >= PARALLEL_COLUMNS_MIN_WIDTH

/** A phone on its side: the compact vertical size class of iOS, where the reader drops its tip. */
@Composable
fun isCompactHeight(): Boolean = LocalConfiguration.current.screenHeightDp.dp < COMPACT_HEIGHT_MAX

/**
 * Whether the actions of a page stand beside its content: on a phone on its side a bar below would take a third of the
 * height and hide what the actions are about.
 */
@Composable
fun placesActionsBeside(): Boolean = isCompactHeight() && LocalConfiguration.current.screenWidthDp.dp >= MEDIUM_WIDTH_MIN

private val COMPACT_HEIGHT_MAX = 480.dp
private val PARALLEL_COLUMNS_MIN_WIDTH = 600.dp

/** The Material 3 medium width class. */
private val MEDIUM_WIDTH_MIN = 600.dp
