package fyi.morsel.data.signals

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.TransactionRunner
import fyi.morsel.data.db.SignalEventDao
import fyi.morsel.data.db.SignalEventEntity
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Manages encrypted local action signals (`signal_events`) including time-window reads,
 * user-triggered history clearing, and bounded retention pruning (365 days / 50,000 rows).
 */
class SignalEventRepository(
    private val signalEventDao: SignalEventDao,
    private val transactionRunner: TransactionRunner,
    private val clock: Clock = Clock.systemUTC(),
    private val zoneIdProvider: () -> ZoneId = ZoneId::systemDefault,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val maxAge: Duration = DEFAULT_MAX_AGE,
    private val maxRows: Int = DEFAULT_MAX_ROWS,
    private val pruneInterval: Duration = DEFAULT_PRUNE_INTERVAL
) {
    private val pruneMutex = Mutex()

    @Volatile
    private var lastPrunedAt: Instant? = null

    fun observeEventsBetween(startInclusive: Instant, endInclusive: Instant): Flow<List<SignalEvent>> =
        signalEventDao.observeEventsBetween(startInclusive.toEpochMilli(), endInclusive.toEpochMilli()).map { rows ->
            rows.mapNotNull { it.toDomainOrNull() }
        }

    suspend fun getEventsBetween(startInclusive: Instant, endInclusive: Instant): List<SignalEvent> =
        signalEventDao.getEventsBetween(startInclusive.toEpochMilli(), endInclusive.toEpochMilli()).mapNotNull {
            it.toDomainOrNull()
        }

    suspend fun recordEvent(draft: SignalEventDraft): Long {
        val occurredAt = draft.occurredAt ?: clock.instant()
        val utcOffsetMinutes = draft.utcOffsetMinutes
            ?: (zoneIdProvider().rules.getOffset(occurredAt).totalSeconds / 60)
        val entity = SignalEventEntity(
            eventType = draft.eventType.name,
            occurredAt = occurredAt.toEpochMilli(),
            utcOffsetMinutes = utcOffsetMinutes,
            itemType = draft.itemType?.name,
            entrySource = draft.entrySource?.name
                ?: draft.aiPrefillOutcome?.name
                ?: draft.goalCreationSource?.name
                ?: draft.goalStatusChangeAction?.name,
            slotId = draft.slot?.name,
            durationMs = draft.durationMs?.let(SignalEventDraft::clampDurationMs),
            countValue = draft.countValue?.let(SignalEventDraft::clampCountValue),
            boolFlag = draft.boolFlag
        )
        return signalEventDao.insertEvent(entity)
    }

    suspend fun clearAll(): Int = withContext(ioDispatcher) {
        signalEventDao.deleteAll()
    }

    /**
     * Opportunistically prunes expired/excess rows at most once per [pruneInterval] off the main thread.
     * Returns the number of rows deleted, or `0` when pruning was skipped due to the throttle.
     */
    suspend fun pruneIfDue(): Int {
        val now = clock.instant()
        val previous = lastPrunedAt
        if (previous != null && !Duration.between(previous, now).isNegative &&
            Duration.between(previous, now) < pruneInterval
        ) {
            return 0
        }
        return pruneMutex.withLock {
            val lockedNow = clock.instant()
            val lockedPrevious = lastPrunedAt
            if (lockedPrevious != null && !Duration.between(lockedPrevious, lockedNow).isNegative &&
                Duration.between(lockedPrevious, lockedNow) < pruneInterval
            ) {
                return@withLock 0
            }
            pruneLocked(lockedNow)
        }
    }

    /** Unconditionally prunes rows older than [maxAge] or beyond [maxRows] off the main thread. */
    suspend fun pruneNow(): Int = pruneMutex.withLock {
        pruneLocked(clock.instant())
    }

    private suspend fun pruneLocked(now: Instant): Int = withContext(ioDispatcher) {
        val cutoffMillis = now.minus(maxAge).toEpochMilli()
        val deleted = transactionRunner.runInTransaction {
            val deletedByAge = signalEventDao.deleteOlderThan(cutoffMillis)
            val deletedByCap = if (signalEventDao.countEvents() > maxRows) {
                signalEventDao.deleteBeyondLimit(maxRows)
            } else {
                0
            }
            deletedByAge + deletedByCap
        }
        lastPrunedAt = now
        deleted
    }

    companion object {
        val DEFAULT_MAX_AGE: Duration = Duration.ofDays(365)
        const val DEFAULT_MAX_ROWS: Int = 50_000
        val DEFAULT_PRUNE_INTERVAL: Duration = Duration.ofHours(24)
    }
}

private fun SignalEventEntity.toDomainOrNull(): SignalEvent? {
    val parsedType = enumValueOfOrNull<SignalEventType>(eventType) ?: return null
    val parsedEntrySource = entrySource?.let { enumValueOfOrNull<SignalEntrySource>(it) }
    val parsedAiOutcome = if (parsedEntrySource == null) {
        entrySource?.let { enumValueOfOrNull<AiPrefillOutcome>(it) }
    } else {
        null
    }
    val parsedGoalCreation = if (parsedEntrySource == null && parsedAiOutcome == null) {
        entrySource?.let { enumValueOfOrNull<GoalCreationSource>(it) }
    } else {
        null
    }
    val parsedGoalStatus = if (parsedEntrySource == null && parsedAiOutcome == null && parsedGoalCreation == null) {
        entrySource?.let { enumValueOfOrNull<GoalStatusChangeAction>(it) }
    } else {
        null
    }
    return SignalEvent(
        id = id,
        eventType = parsedType,
        occurredAt = Instant.ofEpochMilli(occurredAt),
        utcOffsetMinutes = utcOffsetMinutes,
        itemType = itemType?.let { enumValueOfOrNull<ItemType>(it) },
        entrySource = parsedEntrySource,
        aiPrefillOutcome = parsedAiOutcome,
        goalCreationSource = parsedGoalCreation,
        goalStatusChangeAction = parsedGoalStatus,
        slot = slotId?.let { enumValueOfOrNull<EntrySlot>(it) },
        durationMs = durationMs?.let(SignalEventDraft::clampDurationMs),
        countValue = countValue?.let(SignalEventDraft::clampCountValue),
        boolFlag = boolFlag
    )
}

private inline fun <reified T : Enum<T>> enumValueOfOrNull(value: String): T? =
    enumValues<T>().firstOrNull { it.name == value }
