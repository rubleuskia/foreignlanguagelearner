package com.rubleuskia.foreignlanguagelearner.data.di

import kotlinx.coroutines.CancellationException

/** The profile was closed under the work that asked for it. A cancellation: that work has nothing left to act on. */
class ProfileClosedException : CancellationException("No profile is open")
