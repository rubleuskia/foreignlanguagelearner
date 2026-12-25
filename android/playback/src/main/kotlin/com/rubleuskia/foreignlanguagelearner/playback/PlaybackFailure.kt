package com.rubleuskia.foreignlanguagelearner.playback

import androidx.media3.common.PlaybackException
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.unknownFailure

/** What a screen shows when the player stops: a recording that is missing or damaged, else the code for support. */
internal val PlaybackException.interfaceMessage: LocalizableMessage
    get() = when (errorCode) {
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        -> LocalizableMessage("The recording could not be played. Add its file again or download the book again.")
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        -> cause?.localizableMessage ?: unknownFailure(errorCodeName)
        else -> unknownFailure(errorCodeName)
    }
