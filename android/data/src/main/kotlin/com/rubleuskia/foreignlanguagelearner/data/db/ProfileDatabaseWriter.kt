package com.rubleuskia.foreignlanguagelearner.data.db

/**
 * Writes to the database of the open profile for a caller that outlives it, such as a player saving its last position:
 * the profile closes after the write, and a write that comes later is dropped.
 */
fun interface ProfileDatabaseWriter {
    suspend fun write(block: suspend (ProfileDatabase) -> Unit)
}
