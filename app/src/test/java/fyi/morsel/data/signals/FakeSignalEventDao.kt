package fyi.morsel.data.signals

import fyi.morsel.data.db.SignalEventDao
import fyi.morsel.data.db.SignalEventEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

class FakeSignalEventDao(private val onInsert: (() -> Unit)? = null) : SignalEventDao {
    private var nextId = 1L
    internal val rows = LinkedHashMap<Long, SignalEventEntity>()
    private val state = MutableStateFlow(0)

    override suspend fun insertEvent(event: SignalEventEntity): Long {
        onInsert?.invoke()
        val assignedId = if (event.id > 0L) event.id else nextId++
        if (assignedId >= nextId) nextId = assignedId + 1
        rows[assignedId] = event.copy(id = assignedId)
        notifyChanged()
        return assignedId
    }

    override fun observeEventsBetween(startMillis: Long, endMillis: Long): Flow<List<SignalEventEntity>> =
        state.map { snapshotBetween(startMillis, endMillis) }

    override suspend fun getEventsBetween(startMillis: Long, endMillis: Long): List<SignalEventEntity> =
        snapshotBetween(startMillis, endMillis)

    override suspend fun countEvents(): Int = rows.size

    override suspend fun deleteOlderThan(cutoffMillis: Long): Int {
        val toRemove = rows.values.filter { it.occurredAt < cutoffMillis }.map { it.id }
        toRemove.forEach(rows::remove)
        if (toRemove.isNotEmpty()) notifyChanged()
        return toRemove.size
    }

    override suspend fun deleteBeyondLimit(maxRows: Int): Int {
        val keepIds = rows.values
            .sortedWith(compareByDescending<SignalEventEntity> { it.occurredAt }.thenByDescending { it.id })
            .take(maxRows.coerceAtLeast(0))
            .map { it.id }
            .toSet()
        val toRemove = rows.keys.filter { it !in keepIds }
        toRemove.forEach(rows::remove)
        if (toRemove.isNotEmpty()) notifyChanged()
        return toRemove.size
    }

    override suspend fun deleteAll(): Int {
        val removed = rows.size
        rows.clear()
        if (removed > 0) notifyChanged()
        return removed
    }

    private fun snapshotBetween(startMillis: Long, endMillis: Long): List<SignalEventEntity> = rows.values
        .filter { it.occurredAt in startMillis..endMillis }
        .sortedWith(compareBy<SignalEventEntity> { it.occurredAt }.thenBy { it.id })

    private fun notifyChanged() {
        state.value += 1
    }
}

class RecordingSignalEventCollector : SignalEventCollector {
    val recorded = mutableListOf<SignalEventDraft>()

    override fun record(event: SignalEventDraft) {
        recorded += event
    }
}
