package com.rubleuskia.foreignlanguagelearner.di

import android.os.Handler
import android.os.Looper
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityCalendar
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import com.rubleuskia.foreignlanguagelearner.data.activity.ActiveSourceLanguage
import com.rubleuskia.foreignlanguagelearner.data.activity.ActivityHistoryRepository
import com.rubleuskia.foreignlanguagelearner.data.activity.ActivityStatistics
import com.rubleuskia.foreignlanguagelearner.data.activity.ActivityTimeDriver
import com.rubleuskia.foreignlanguagelearner.data.activity.ActivityTracking
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileComponent
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScoped
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.EntryPoint
import dagger.hilt.EntryPoints
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** The activity services of one profile: the history rows, the statistics cache and the time recorder. */
@Module
@InstallIn(ProfileComponent::class)
object ActivityProfileModule {
    @Provides
    @ProfileScoped
    fun statistics(
        database: ProfileDatabase,
        storage: ProfileStorage,
        profile: AccountProfile,
        scope: CoroutineScope,
    ): ActivityStatistics = ActivityStatistics(database, ActivityStatistics.cacheFile(storage, profile.id), scope)

    @Provides
    @ProfileScoped
    fun history(database: ProfileDatabase, statistics: ActivityStatistics): ActivityHistoryRepository =
        ActivityHistoryRepository(database, statistics::invalidate)

    /** Time is recorded under the book's language; a book that is gone falls back to the active language. */
    @Provides
    @ProfileScoped
    fun timeDriver(
        database: ProfileDatabase,
        settings: ProfileSettings,
        history: ActivityHistoryRepository,
        scope: CoroutineScope,
    ): ActivityTimeDriver = ActivityTimeDriver(
        history = history,
        language = { itemID ->
            database.learningItems().get(itemID)?.sourceLanguageCode?.let(SourceLanguage::canonical)
                ?: ActiveSourceLanguage.current(settings)
        },
        parentScope = scope,
    )
}

/** The profile-scoped activity objects reachable from the active [ProfileComponent]. */
@EntryPoint
@InstallIn(ProfileComponent::class)
interface ActivityEntryPoint {
    fun database(): ProfileDatabase

    fun settings(): ProfileSettings

    fun history(): ActivityHistoryRepository

    fun statistics(): ActivityStatistics

    fun timeDriver(): ActivityTimeDriver
}

/**
 * What the activity dashboard needs: the active profile's services, the clock and the calendar (Monday first, as
 * `ActivityDashboardView.calendar`). Tests substitute all three.
 */
interface ActivityServices {
    val entry: ActivityEntryPoint

    val calendar: ActivityCalendar
        get() = ActivityCalendar(ZoneId.systemDefault(), DayOfWeek.MONDAY)

    fun now(): Instant = Instant.now()
}

@Singleton
class ProfileActivityServices @Inject constructor(private val manager: ProfileScopeManager) : ActivityServices {
    override val entry: ActivityEntryPoint
        get() = EntryPoints.get(
            checkNotNull(manager.active.value) { "No profile is open" }.component,
            ActivityEntryPoint::class.java,
        )
}

/**
 * The app-wide [ActivityTracking] the reader and playback screens inject. It forwards to the active profile's
 * [ActivityTimeDriver] and feeds it the process lifecycle, the counterpart of `scenePhase` in
 * `ReadingActivityModifier`: leaving the foreground saves the pending seconds and restarts the clock, and reading
 * counts only while the process is started. The driver of a profile opened after the process came to the foreground
 * learns the current state when its first session starts.
 */
@Singleton
class ProfileActivityTracking @Inject constructor(private val manager: ProfileScopeManager) :
    ActivityTracking, DefaultLifecycleObserver {
    private val lifecycle: Lifecycle get() = ProcessLifecycleOwner.get().lifecycle

    init {
        val register = Runnable { lifecycle.addObserver(this) }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            register.run()
        } else {
            Handler(Looper.getMainLooper()).post(register)
        }
    }

    private val driver: ActivityTimeDriver?
        get() = manager.active.value?.let { EntryPoints.get(it.component, ActivityEntryPoint::class.java).timeDriver() }

    override fun onStart(owner: LifecycleOwner) {
        driver?.setForeground(true)
    }

    override fun onStop(owner: LifecycleOwner) {
        driver?.setForeground(false)
    }

    override fun startReading(itemID: UUID) = session { it.startReading(itemID) }

    override fun startListening(itemID: UUID) = session { it.startListening(itemID) }

    override fun stop() {
        driver?.stop()
    }

    private fun session(start: (ActivityTimeDriver) -> Unit) {
        val current = driver ?: return
        current.setForeground(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        start(current)
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ActivityModule {
    @Binds
    abstract fun services(implementation: ProfileActivityServices): ActivityServices

    @Binds
    abstract fun tracking(implementation: ProfileActivityTracking): ActivityTracking
}
