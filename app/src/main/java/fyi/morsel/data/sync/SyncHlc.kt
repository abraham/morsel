package fyi.morsel.data.sync

import fyi.morsel.data.db.SyncLocalStateDao
import fyi.morsel.data.db.SyncLocalStateEntity
import java.time.Clock
import kotlin.math.abs

/**
 * Hybrid Logical Clock (HLC) version tuple `(wallMs, counter, deviceId)` with fixed-width canonical string
 * encoding `hex16(wallMs) "." hex8(counter) "." deviceId` (specs/device-sync.md Section 5.3).
 *
 * Ordinal string comparison of [encode] equals tuple comparison of [compareTo].
 */
data class Hlc(val wallMs: Long, val counter: Long, val deviceId: String) : Comparable<Hlc> {
    init {
        require(wallMs in 0L until MAX_WALL_MS) {
            "HLC wallMs must be in 0 until $MAX_WALL_MS (got $wallMs)"
        }
        require(counter in 0L until MAX_COUNTER) {
            "HLC counter must be in 0 until $MAX_COUNTER (got $counter)"
        }
        SyncCrypto.requireCanonicalUuid(deviceId, "deviceId")
    }

    fun encode(): String = "${encodeHexFixed(wallMs, WALL_HEX_WIDTH)}.${encodeHexFixed(counter, COUNTER_HEX_WIDTH)}." +
        deviceId

    override fun toString(): String = encode()

    override fun compareTo(other: Hlc): Int {
        val wallCmp = wallMs.compareTo(other.wallMs)
        if (wallCmp != 0) return wallCmp
        val counterCmp = counter.compareTo(other.counter)
        if (counterCmp != 0) return counterCmp
        return deviceId.compareTo(other.deviceId)
    }

    companion object {
        /** Upper bound (exclusive): `2^53`. Any `wallMs >= MAX_WALL_MS` is malformed per Section 5.3. */
        const val MAX_WALL_MS: Long = 1L shl 53

        /** Upper bound (exclusive): `0xffffffff`. Any `counter == MAX_COUNTER` is malformed per Section 5.3. */
        const val MAX_COUNTER: Long = 0xFFFF_FFFFL

        const val WALL_HEX_WIDTH = 16
        const val COUNTER_HEX_WIDTH = 8
        const val ENCODED_LENGTH = WALL_HEX_WIDTH + 1 + COUNTER_HEX_WIDTH + 1 + 36
        private const val HEX_DIGITS = "0123456789abcdef"

        fun parse(raw: String): Hlc = parseOrNull(raw)
            ?: throw IllegalArgumentException("Malformed HLC string: '$raw'")

        fun parseOrNull(raw: String): Hlc? {
            if (raw.length != ENCODED_LENGTH) return null
            if (raw[WALL_HEX_WIDTH] != '.' || raw[WALL_HEX_WIDTH + 1 + COUNTER_HEX_WIDTH] != '.') return null

            val wallMs = parseStrictLowercaseHexLongOrNull(raw, start = 0, length = WALL_HEX_WIDTH) ?: return null
            if (wallMs < 0L || wallMs >= MAX_WALL_MS) return null

            val counter = parseStrictLowercaseHexLongOrNull(
                raw,
                start = WALL_HEX_WIDTH + 1,
                length = COUNTER_HEX_WIDTH
            ) ?: return null
            if (counter < 0L || counter >= MAX_COUNTER) return null

            val deviceId = raw.substring(WALL_HEX_WIDTH + 1 + COUNTER_HEX_WIDTH + 1)
            return try {
                Hlc(wallMs = wallMs, counter = counter, deviceId = deviceId)
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        private fun encodeHexFixed(value: Long, width: Int): String {
            val chars = CharArray(width)
            var remaining = value
            for (i in width - 1 downTo 0) {
                chars[i] = HEX_DIGITS[(remaining and 0x0FL).toInt()]
                remaining = remaining ushr 4
            }
            return String(chars)
        }

        private fun parseStrictLowercaseHexLongOrNull(raw: String, start: Int, length: Int): Long? {
            var acc = 0L
            for (i in start until start + length) {
                val nibble = when (val ch = raw[i]) {
                    in '0'..'9' -> ch - '0'
                    in 'a'..'f' -> ch - 'a' + 10
                    else -> return null
                }
                acc = (acc shl 4) or nibble.toLong()
            }
            return acc
        }
    }
}

/**
 * Pure local HLC clock state `(l, c)` implementing the Section 5.3 local-write and remote-observe rules.
 */
data class HlcClockState(val wallMs: Long = 0L, val counter: Long = 0L) {
    init {
        require(wallMs in 0L until Hlc.MAX_WALL_MS) {
            "HlcClockState wallMs must be in 0 until ${Hlc.MAX_WALL_MS} (got $wallMs)"
        }
        require(counter in 0L until Hlc.MAX_COUNTER) {
            "HlcClockState counter must be in 0 until ${Hlc.MAX_COUNTER} (got $counter)"
        }
    }

    /**
     * Local write rule: `l' = max(l, pt)`; `c' = (l' == l) ? c + 1 : 0`.
     * Returns the updated clock state and the emitted `(l', c', selfDeviceId)` [Hlc].
     */
    fun tick(physicalTimeMs: Long, selfDeviceId: String): Pair<HlcClockState, Hlc> {
        require(physicalTimeMs in 0L until Hlc.MAX_WALL_MS) {
            "Physical time must be in 0 until ${Hlc.MAX_WALL_MS} (got $physicalTimeMs)"
        }
        val nextWall = maxOf(wallMs, physicalTimeMs)
        val nextCounter = if (nextWall == wallMs) counter + 1L else 0L
        check(nextCounter < Hlc.MAX_COUNTER) { "HLC counter overflow at wallMs=$nextWall" }
        val nextState = HlcClockState(wallMs = nextWall, counter = nextCounter)
        return nextState to Hlc(wallMs = nextWall, counter = nextCounter, deviceId = selfDeviceId)
    }

    /**
     * Remote-observation rule for greatest observed `(remoteWallMs, remoteCounter)`:
     * `l' = max(l, lm, pt)`;
     * `c' = max(c, cm) + 1` if `l' == l == lm`, `c + 1` if `l' == l`, `cm + 1` if `l' == lm`, else `0`.
     */
    fun observe(remoteWallMs: Long, remoteCounter: Long, physicalTimeMs: Long): HlcClockState {
        require(remoteWallMs in 0L until Hlc.MAX_WALL_MS) {
            "Remote wallMs must be in 0 until ${Hlc.MAX_WALL_MS} (got $remoteWallMs)"
        }
        require(remoteCounter in 0L until Hlc.MAX_COUNTER) {
            "Remote counter must be in 0 until ${Hlc.MAX_COUNTER} (got $remoteCounter)"
        }
        require(physicalTimeMs in 0L until Hlc.MAX_WALL_MS) {
            "Physical time must be in 0 until ${Hlc.MAX_WALL_MS} (got $physicalTimeMs)"
        }

        val nextWall = maxOf(wallMs, remoteWallMs, physicalTimeMs)
        val nextCounter = when {
            nextWall == wallMs && nextWall == remoteWallMs -> maxOf(counter, remoteCounter) + 1L
            nextWall == wallMs -> counter + 1L
            nextWall == remoteWallMs -> remoteCounter + 1L
            else -> 0L
        }
        check(nextCounter < Hlc.MAX_COUNTER) { "HLC counter overflow observing remote wallMs=$remoteWallMs" }
        return HlcClockState(wallMs = nextWall, counter = nextCounter)
    }

    fun observe(remote: Hlc, physicalTimeMs: Long): HlcClockState =
        observe(remoteWallMs = remote.wallMs, remoteCounter = remote.counter, physicalTimeMs = physicalTimeMs)

    fun observeAll(remotes: Collection<Hlc>, physicalTimeMs: Long): HlcClockState {
        val greatest = remotes.maxOrNull() ?: return this
        return observe(greatest, physicalTimeMs)
    }
}

/**
 * Advisory-only clock-skew warnings surfaced in `SyncSettingsScreen` (Section 5.3). Neither blocks sync.
 */
data class SyncClockSkewEvaluation(val checkDeviceClock: Boolean, val peerClockAhead: Boolean)

object HlcClockWarnings {
    const val SKEW_WARNING_THRESHOLD_MS: Long = 5L * 60L * 1000L

    fun evaluate(localNowMs: Long, serverNowMs: Long?, maxObservedRemoteWallMs: Long?): SyncClockSkewEvaluation {
        val checkDeviceClock = serverNowMs != null && abs(localNowMs - serverNowMs) > SKEW_WARNING_THRESHOLD_MS
        val referenceNowMs = serverNowMs ?: localNowMs
        val peerClockAhead = maxObservedRemoteWallMs != null &&
            (maxObservedRemoteWallMs - referenceNowMs) > SKEW_WARNING_THRESHOLD_MS
        return SyncClockSkewEvaluation(
            checkDeviceClock = checkDeviceClock,
            peerClockAhead = peerClockAhead
        )
    }
}

/**
 * Persists the local HLC `(hlc_wall_ms, hlc_counter)` in `sync_local_state` while preserving `next_manifest_seq`
 * and `last_synced_at`. Callers MUST invoke [nextLocal] and [observeRemote] inside the same Room transaction as
 * the write or merge that consumes them.
 */
class PersistentHlcClock(private val localStateDao: SyncLocalStateDao, private val clock: Clock = Clock.systemUTC()) {
    suspend fun currentState(): HlcClockState {
        val row = localStateDao.getState() ?: return HlcClockState()
        return HlcClockState(wallMs = row.hlcWallMs, counter = row.hlcCounter)
    }

    suspend fun nextLocal(selfDeviceId: String): Hlc {
        val row = localStateDao.getState() ?: SyncLocalStateEntity()
        val (nextState, hlc) = HlcClockState(wallMs = row.hlcWallMs, counter = row.hlcCounter)
            .tick(physicalTimeMs = clock.millis(), selfDeviceId = selfDeviceId)
        localStateDao.upsertState(
            row.copy(
                hlcWallMs = nextState.wallMs,
                hlcCounter = nextState.counter
            )
        )
        return hlc
    }

    suspend fun observeRemote(remoteVersions: Collection<Hlc>): HlcClockState {
        val row = localStateDao.getState() ?: SyncLocalStateEntity()
        val initial = HlcClockState(wallMs = row.hlcWallMs, counter = row.hlcCounter)
        if (remoteVersions.isEmpty()) return initial
        val nextState = initial.observeAll(remoteVersions, physicalTimeMs = clock.millis())
        localStateDao.upsertState(
            row.copy(
                hlcWallMs = nextState.wallMs,
                hlcCounter = nextState.counter
            )
        )
        return nextState
    }

    suspend fun advancePast(seededVersions: Collection<Hlc>): HlcClockState = observeRemote(seededVersions)
}
