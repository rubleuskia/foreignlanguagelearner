package com.rubleuskia.foreignlanguagelearner.data.activity

import java.util.UUID

/**
 * What the reader and playback screens tell the time recorder, the counterpart of
 * `readingActivity(language:isPlaying:)` in `App/Services/ActivityTimeRecorder.swift`. One session at a time:
 * after [startReading] time counts while the app is in the foreground, after [startListening] it counts in the
 * background too (audio keeps playing), [stop] ends the session. A reader that starts audio calls
 * [startListening] and goes back to [startReading] when the audio pauses, so reading and listening together
 * count once, as on iOS. The language comes from the book; the calls are cheap and may come from the main thread.
 */
interface ActivityTracking {
    fun startReading(itemID: UUID)

    fun startListening(itemID: UUID)

    fun stop()
}
