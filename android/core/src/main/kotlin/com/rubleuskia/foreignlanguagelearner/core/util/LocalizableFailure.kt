package com.rubleuskia.foreignlanguagelearner.core.util

import java.io.FileNotFoundException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.NoSuchFileException
import javax.net.ssl.SSLException

/** A failure whose reason the screens show in the interface language; its `message` stays English for logs. */
interface LocalizableFailure {
    val text: LocalizableMessage
}

/**
 * What a screen shows for any failure (`interfaceText` on iOS). The app's own failures carry a text. The text of a system
 * failure is English or in the language of the phone, so the app names its kind, and an unknown one keeps the name of
 * its class for support.
 */
val Throwable.localizableMessage: LocalizableMessage
    get() = when {
        this is LocalizableFailure -> text
        generateSequence(this) { it.cause }.take(MAXIMUM_CAUSES).any { it.isOutOfSpace } -> LocalizableMessage(
            "The file could not be saved. Check the free space on the device and try again.",
        )
        this is SocketTimeoutException -> LocalizableMessage("The request timed out. Try again.")
        this is UnknownHostException || this is SocketException || this is SSLException ->
            LocalizableMessage("No network connection. Check the connection and try again.")
        this is FileNotFoundException || this is NoSuchFileException ->
            LocalizableMessage("The file could not be read. Choose it again.")
        else -> unknownFailure(javaClass.simpleName)
    }

/** The message about a failure the app has no words for; [name] is for support. */
fun unknownFailure(name: String): LocalizableMessage =
    LocalizableMessage("Something went wrong. Please try again. (%@)", name)

/** The kernel's code is only in the text of an `IOException`; the database has a class of Android for it. */
private val Throwable.isOutOfSpace: Boolean
    get() = message.orEmpty().contains("ENOSPC") || javaClass.simpleName == "SQLiteFullException"

private const val MAXIMUM_CAUSES = 8
