package com.rubleuskia.foreignlanguagelearner.ui.reader

import com.rubleuskia.foreignlanguagelearner.core.context.ContextWordRow
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackRate

/** What the explanation sheet can do; [onOpenTranslationHelp] leads to "How to get translations", [onSignIn] to the account. */
data class ExplanationCallbacks(
    val onSave: () -> Unit,
    val onClose: () -> Unit,
    val onRetry: () -> Unit,
    val onListen: () -> Unit,
    val onRate: (PlaybackRate) -> Unit,
    val onOpenTranslationHelp: () -> Unit,
    val onSignIn: () -> Unit,
    val onToggleWord: (ContextWordRow) -> Unit = {},
    val onRetryWord: (ContextWordRow) -> Unit = {},
)
