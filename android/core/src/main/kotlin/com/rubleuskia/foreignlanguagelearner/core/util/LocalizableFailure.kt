package com.rubleuskia.foreignlanguagelearner.core.util

/** A failure whose reason the screens show in the interface language; its `message` stays English for logs. */
interface LocalizableFailure {
    val text: LocalizableMessage
}

/** What to show for any failure: its [LocalizableFailure.text], else its message, which may itself be a key. */
val Throwable.localizableMessage: LocalizableMessage
    get() = (this as? LocalizableFailure)?.text ?: LocalizableMessage(message ?: toString())
