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

/** Whether the reader is wide enough for the "Two columns" parallel text mode (`docs/PARALLEL_TEXT.md` §1: 600 dp). */
@Composable
fun allowsParallelColumns(): Boolean = LocalConfiguration.current.screenWidthDp.dp >= PARALLEL_COLUMNS_MIN_WIDTH

/** A phone on its side: the compact vertical size class of iOS, where the reader drops its tip. */
@Composable
fun isCompactHeight(): Boolean = LocalConfiguration.current.screenHeightDp.dp < COMPACT_HEIGHT_MAX

private val COMPACT_HEIGHT_MAX = 480.dp
private val PARALLEL_COLUMNS_MIN_WIDTH = 600.dp
