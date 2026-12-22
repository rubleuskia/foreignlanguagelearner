package com.rubleuskia.foreignlanguagelearner.data.translation

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase

object TestDatabases {
    /** An in-memory profile database whose Room executors run inline, so `runTest`'s virtual time drives the coordinators. */
    fun inline(): ProfileDatabase =
        Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ProfileDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
}
