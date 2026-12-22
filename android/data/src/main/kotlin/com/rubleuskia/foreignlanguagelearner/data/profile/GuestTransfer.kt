package com.rubleuskia.foreignlanguagelearner.data.profile

import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceSettings
import java.io.IOException

/**
 * The one-time move of guest data into a signed-in account, with the same rules as `AccountModel` on iOS:
 * offered only while the guest is active, never after a transfer already happened on this device
 * (`account.guest-transferred.v1`), and only into an account without data. The move itself is all or nothing.
 */
class GuestTransfer(private val storage: ProfileStorage, private val settings: DeviceSettings) {
    /** True when signing in to [target] should ask whether to move the guest's data. */
    suspend fun isOffered(active: AccountProfile, target: AccountProfile, guestHasLearningData: Boolean): Boolean =
        active.isGuest && !target.isGuest && guestHasLearningData && !settings.isGuestTransferred() && storage.isEmpty(target.id)

    /** Moves the guest's data into [target] and remembers that the transfer happened. */
    @Throws(IOException::class, ProfileStorageException::class)
    suspend fun transfer(target: AccountProfile) {
        require(!target.isGuest) { "Guest data moves only into an account" }
        if (settings.isGuestTransferred()) throw ProfileStorageException.AlreadyTransferred()
        storage.moveGuest(target.id)
        settings.markGuestTransferred()
    }
}
