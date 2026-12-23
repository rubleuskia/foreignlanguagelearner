package com.rubleuskia.foreignlanguagelearner.ui.practice

/** What the listening screen can ask for. */
class ListeningActions(
    val play: () -> Unit = {},
    val choose: (String) -> Unit = {},
    val retry: () -> Unit = {},
    val advance: () -> Unit = {},
    val close: () -> Unit = {},
)
