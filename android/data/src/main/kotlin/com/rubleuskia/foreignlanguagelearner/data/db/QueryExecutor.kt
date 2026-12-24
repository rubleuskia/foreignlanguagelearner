package com.rubleuskia.foreignlanguagelearner.data.db

import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Runs the queries and transactions of one database and can wait until none is left. */
internal class QueryExecutor : Executor {
    private val lock = ReentrantLock()
    private val idle = lock.newCondition()
    private var running = 0

    override fun execute(command: Runnable) {
        lock.withLock { running += 1 }
        threads.execute {
            try {
                command.run()
            } finally {
                lock.withLock {
                    running -= 1
                    if (running == 0) idle.signalAll()
                }
            }
        }
    }

    /** Room starts a waiting transaction from the one before it, so a queue of them counts as running throughout. */
    fun awaitIdle() = lock.withLock {
        while (running > 0) idle.await()
    }

    private companion object {
        /** As many as Room's own pool, which every database of the process shares too. */
        const val THREADS = 4

        val threads: Executor = AtomicInteger().let { number ->
            Executors.newFixedThreadPool(THREADS) { Thread(it, "profile-database-${number.incrementAndGet()}") }
        }
    }
}
