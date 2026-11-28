package fyi.morsel.data.goals

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.Preparation
import fyi.morsel.data.TransactionRunner
import fyi.morsel.data.db.GoalDao
import fyi.morsel.data.db.GoalEntity
import fyi.morsel.data.sync.SyncRecordWriter
import fyi.morsel.data.validateUuid
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class GoalRepository(
    private val goalDao: GoalDao,
    private val transactionRunner: TransactionRunner,
    private val clock: Clock = Clock.systemUTC(),
    private val syncRecordWriter: SyncRecordWriter? = null
) {
    fun observeAllGoals(): Flow<List<Goal>> = goalDao.observeAllGoals().map { rows ->
        rows.mapNotNull { it.toDomainOrNull() }
    }

    fun observeActiveGoals(): Flow<List<Goal>> = goalDao.observeActiveGoals().map { rows ->
        rows.mapNotNull { it.toDomainOrNull() }
    }

    fun observePinnedActiveGoals(): Flow<List<Goal>> = goalDao.observePinnedActiveGoals().map { rows ->
        rows.mapNotNull { it.toDomainOrNull() }
    }

    fun observeActiveGoalCount(): Flow<Int> = goalDao.observeActiveGoalCount()

    suspend fun hasAnyGoals(): Boolean = goalDao.hasAnyGoals()

    suspend fun getGoal(goalId: Long): Goal? = goalDao.getGoal(goalId)?.toDomainOrNull()

    suspend fun countPinnedActiveGoals(): Int = goalDao.countPinnedActiveGoals()

    suspend fun createGoal(input: GoalInput, uuid: String = UUID.randomUUID().toString()): Long {
        val validatedUuid = validateUuid(uuid)
        val validated = validateInput(input)
        val nowMillis = clock.instant().toEpochMilli()

        return transactionRunner.runInTransaction {
            val effectivePinned = validated.status == GoalStatus.ACTIVE &&
                validated.pinnedToHome &&
                goalDao.countPinnedActiveGoals() < MAX_PINNED_GOALS
            val entity = validated.toEntity(
                id = 0,
                uuid = validatedUuid,
                pinnedToHome = effectivePinned,
                createdAt = nowMillis,
                updatedAt = nowMillis
            )
            val id = goalDao.insertGoal(entity)
            syncRecordWriter?.captureGoal(entity.copy(id = id))
            id
        }
    }

    suspend fun updateGoal(goalId: Long, input: GoalInput): Boolean {
        val validated = validateInput(input)
        val nowMillis = clock.instant().toEpochMilli()

        return transactionRunner.runInTransaction {
            val existing = goalDao.getGoal(goalId) ?: return@runInTransaction false
            val wantsPin = validated.status == GoalStatus.ACTIVE && validated.pinnedToHome
            val canPin = if (!wantsPin) {
                false
            } else if (existing.pinnedToHome && existing.status == GoalStatus.ACTIVE.name) {
                true
            } else {
                goalDao.countPinnedActiveGoals() < MAX_PINNED_GOALS
            }

            val updatedEntity = validated.toEntity(
                id = existing.id,
                uuid = existing.uuid,
                pinnedToHome = canPin,
                createdAt = existing.createdAt,
                updatedAt = nowMillis
            )
            val updated = goalDao.updateGoal(updatedEntity) > 0
            if (updated) {
                syncRecordWriter?.captureGoal(updatedEntity)
            }
            updated
        }
    }

    suspend fun setStatus(goalId: Long, status: GoalStatus): Boolean {
        val nowMillis = clock.instant().toEpochMilli()
        return transactionRunner.runInTransaction {
            val existing = goalDao.getGoal(goalId) ?: return@runInTransaction false
            // Pausing or archiving frees up Home pin slots automatically.
            val nextPinned = if (status == GoalStatus.ACTIVE) existing.pinnedToHome else false
            val updated = goalDao.updateStatus(
                goalId = goalId,
                status = status.name,
                pinnedToHome = nextPinned,
                updatedAt = nowMillis
            ) > 0
            if (updated) {
                syncRecordWriter?.captureGoal(
                    existing.copy(status = status.name, pinnedToHome = nextPinned, updatedAt = nowMillis)
                )
            }
            updated
        }
    }

    suspend fun setPinned(goalId: Long, pinned: Boolean): PinGoalResult {
        val nowMillis = clock.instant().toEpochMilli()
        return transactionRunner.runInTransaction {
            val existing = goalDao.getGoal(goalId) ?: return@runInTransaction PinGoalResult.NotFound
            if (pinned) {
                if (existing.status != GoalStatus.ACTIVE.name) return@runInTransaction PinGoalResult.NotFound
                if (!existing.pinnedToHome && goalDao.countPinnedActiveGoals() >= MAX_PINNED_GOALS) {
                    return@runInTransaction PinGoalResult.LimitReached
                }
            }
            goalDao.updatePinned(goalId = goalId, pinnedToHome = pinned, updatedAt = nowMillis)
            syncRecordWriter?.captureGoal(existing.copy(pinnedToHome = pinned, updatedAt = nowMillis))
            PinGoalResult.Updated
        }
    }

    suspend fun deleteGoal(goalId: Long): Goal? = transactionRunner.runInTransaction {
        val existingEntity = goalDao.getGoal(goalId) ?: return@runInTransaction null
        val existing = existingEntity.toDomainOrNull() ?: return@runInTransaction null
        goalDao.deleteGoalById(goalId)
        syncRecordWriter?.captureDeleteGoal(existingEntity.uuid)
        existing
    }

    suspend fun restoreGoal(goal: Goal): Long = transactionRunner.runInTransaction {
        val canPin = goal.status == GoalStatus.ACTIVE &&
            goal.pinnedToHome &&
            goalDao.countPinnedActiveGoals() < MAX_PINNED_GOALS
        val entity = GoalEntity(
            uuid = validateUuid(goal.uuid),
            title = goal.title,
            motivationNote = goal.motivationNote,
            category = goal.category.name,
            operator = goal.operator.name,
            targetCount = goal.targetCount,
            targetUnit = goal.targetUnit.name,
            period = goal.period.name,
            originsCsv = encodePreparations(goal.preparations),
            slotId = goal.slot?.name,
            maxDriftMinutes = goal.maxDriftMinutes,
            cutoffMinute = goal.cutoffMinute,
            maxWindowMinutes = goal.maxWindowMinutes,
            keyword = goal.keyword,
            itemTypeFilter = goal.itemTypeFilter?.name,
            requireFlag = goal.requireFlag,
            startDate = goal.startDate.toString(),
            endDate = goal.endDate?.toString(),
            status = goal.status.name,
            pinnedToHome = canPin,
            createdAt = goal.createdAt.toEpochMilli(),
            updatedAt = clock.instant().toEpochMilli()
        )
        val id = goalDao.insertGoal(entity)
        syncRecordWriter?.captureGoal(entity.copy(id = id))
        id
    }

    private fun validateInput(input: GoalInput): GoalInput {
        val title = input.title.trim()
        require(title.isNotEmpty() && title.length <= MAX_TITLE_LENGTH) {
            "Goal title must be 1..$MAX_TITLE_LENGTH characters"
        }
        val motivation = input.motivationNote?.trim()?.takeIf { it.isNotEmpty() }
        require(motivation == null || motivation.length <= MAX_MOTIVATION_LENGTH) {
            "Motivation note must be <= $MAX_MOTIVATION_LENGTH characters"
        }
        require(input.targetCount in MIN_TARGET_COUNT..MAX_TARGET_COUNT) {
            "Target count must be in $MIN_TARGET_COUNT..$MAX_TARGET_COUNT"
        }
        require(input.targetUnit in input.category.allowedUnits()) {
            "Unit ${input.targetUnit} is not allowed for category ${input.category}"
        }
        require(input.endDate == null || !input.endDate.isBefore(input.startDate)) {
            "Goal endDate must not precede startDate"
        }

        val preparations = if (input.category == GoalCategory.PREPARATION) input.preparations else emptySet()
        val slot = if (input.category == GoalCategory.MEAL_SLOT_CONSISTENCY ||
            input.category == GoalCategory.PLATE_BALANCE
        ) {
            input.slot
        } else {
            null
        }
        val maxDrift = if (input.category == GoalCategory.MEAL_SLOT_CONSISTENCY) {
            input.maxDriftMinutes?.also { require(it in 5..180) { "maxDriftMinutes must be in 5..180" } }
        } else {
            null
        }
        val cutoffMinute = if (input.category == GoalCategory.EATING_WINDOW) {
            input.cutoffMinute?.also { require(it in 0..1679) { "cutoffMinute must be in 0..1679" } }
        } else {
            null
        }
        val maxWindowMinutes = if (input.category == GoalCategory.EATING_WINDOW && cutoffMinute == null) {
            input.maxWindowMinutes?.also { require(it in 60..1440) { "maxWindowMinutes must be in 60..1440" } }
        } else {
            null
        }
        val keyword = if (input.category == GoalCategory.KEYWORD_FREQUENCY ||
            input.category == GoalCategory.PLATE_BALANCE
        ) {
            input.keyword?.trim()
        } else {
            null
        }
        val itemTypeFilter = if (input.category == GoalCategory.PREPARATION ||
            input.category == GoalCategory.KEYWORD_FREQUENCY
        ) {
            input.itemTypeFilter
        } else {
            null
        }
        val requireFlag = if (input.category == GoalCategory.LOGGING_HABIT ||
            input.category == GoalCategory.PLAN_ADHERENCE
        ) {
            input.requireFlag
        } else {
            false
        }

        when (input.category) {
            GoalCategory.PREPARATION -> require(preparations.isNotEmpty()) {
                "PREPARATION goal requires at least one preparation"
            }

            GoalCategory.MEAL_SLOT_CONSISTENCY -> require(slot != null) { "MEAL_SLOT_CONSISTENCY requires a slot" }

            GoalCategory.EATING_WINDOW -> require(cutoffMinute != null || maxWindowMinutes != null) {
                "EATING_WINDOW requires cutoffMinute or maxWindowMinutes"
            }

            GoalCategory.KEYWORD_FREQUENCY -> require(
                keyword != null && keyword.length in MIN_KEYWORD_LENGTH..MAX_KEYWORD_LENGTH
            ) {
                "KEYWORD_FREQUENCY requires a keyword of $MIN_KEYWORD_LENGTH..$MAX_KEYWORD_LENGTH characters"
            }

            GoalCategory.PLATE_BALANCE -> {
                val spec = PlateBalanceGoalSpec.parse(keyword)
                require(spec != null) { "PLATE_BALANCE requires a valid PlateBalanceGoalSpec in keyword" }
                require(input.targetUnit in spec.ruleType.allowedUnits()) {
                    "Unit ${input.targetUnit} is not allowed for plate balance rule ${spec.ruleType}"
                }
            }

            GoalCategory.LOGGING_HABIT,
            GoalCategory.PLAN_ADHERENCE -> Unit
        }

        return input.copy(
            title = title,
            motivationNote = motivation,
            preparations = preparations,
            slot = slot,
            maxDriftMinutes = maxDrift,
            cutoffMinute = cutoffMinute,
            maxWindowMinutes = maxWindowMinutes,
            keyword = keyword,
            itemTypeFilter = itemTypeFilter,
            requireFlag = requireFlag
        )
    }

    companion object {
        const val MAX_TITLE_LENGTH: Int = 120
        const val MAX_MOTIVATION_LENGTH: Int = 280
        const val MIN_TARGET_COUNT: Int = 1
        const val MAX_TARGET_COUNT: Int = 99
        const val MIN_KEYWORD_LENGTH: Int = 2
        const val MAX_KEYWORD_LENGTH: Int = 40
        const val MAX_PINNED_GOALS: Int = 3
    }
}

private fun GoalInput.toEntity(
    id: Long,
    uuid: String,
    pinnedToHome: Boolean,
    createdAt: Long,
    updatedAt: Long
): GoalEntity = GoalEntity(
    id = id,
    uuid = uuid,
    title = title,
    motivationNote = motivationNote,
    category = category.name,
    operator = operator.name,
    targetCount = targetCount,
    targetUnit = targetUnit.name,
    period = period.name,
    originsCsv = encodePreparations(preparations),
    slotId = slot?.name,
    maxDriftMinutes = maxDriftMinutes,
    cutoffMinute = cutoffMinute,
    maxWindowMinutes = maxWindowMinutes,
    keyword = keyword,
    itemTypeFilter = itemTypeFilter?.name,
    requireFlag = requireFlag,
    startDate = startDate.toString(),
    endDate = endDate?.toString(),
    status = status.name,
    pinnedToHome = pinnedToHome,
    createdAt = createdAt,
    updatedAt = updatedAt
)

private fun encodePreparations(preparations: Set<Preparation>): String? = preparations
    .takeIf { it.isNotEmpty() }
    ?.map { it.name }
    ?.sorted()
    ?.joinToString(",")

private fun decodePreparations(csv: String?): Set<Preparation> {
    if (csv.isNullOrBlank()) return emptySet()
    return csv.split(",")
        .mapNotNull { token -> enumValueOfOrNull<Preparation>(token.trim()) }
        .toSet()
}

private fun GoalEntity.toDomainOrNull(): Goal? {
    val parsedCategory = if (category == "ORIGIN") {
        GoalCategory.PREPARATION
    } else {
        enumValueOfOrNull<GoalCategory>(category)
    } ?: return null
    val parsedOperator = enumValueOfOrNull<GoalOperator>(operator) ?: return null
    val parsedUnit = enumValueOfOrNull<GoalTargetUnit>(targetUnit) ?: return null
    val parsedPeriod = enumValueOfOrNull<GoalPeriod>(period) ?: return null
    val parsedStatus = enumValueOfOrNull<GoalStatus>(status) ?: GoalStatus.ACTIVE
    val parsedStart = parseDateOrNull(startDate) ?: return null
    val parsedEnd = endDate?.let(::parseDateOrNull)

    return Goal(
        id = id,
        uuid = uuid,
        title = title,
        motivationNote = motivationNote,
        category = parsedCategory,
        operator = parsedOperator,
        targetCount = targetCount,
        targetUnit = parsedUnit,
        period = parsedPeriod,
        preparations = decodePreparations(originsCsv),
        slot = slotId?.let { enumValueOfOrNull<EntrySlot>(it) },
        maxDriftMinutes = maxDriftMinutes,
        cutoffMinute = cutoffMinute,
        maxWindowMinutes = maxWindowMinutes,
        keyword = keyword,
        itemTypeFilter = itemTypeFilter?.let { enumValueOfOrNull<ItemType>(it) },
        requireFlag = requireFlag,
        startDate = parsedStart,
        endDate = parsedEnd,
        status = parsedStatus,
        pinnedToHome = pinnedToHome,
        createdAt = Instant.ofEpochMilli(createdAt),
        updatedAt = Instant.ofEpochMilli(updatedAt)
    )
}

private fun parseDateOrNull(raw: String): LocalDate? = try {
    LocalDate.parse(raw)
} catch (_: Exception) {
    null
}

private inline fun <reified T : Enum<T>> enumValueOfOrNull(value: String): T? =
    enumValues<T>().firstOrNull { it.name == value }
