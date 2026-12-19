package com.xjb.kaoyancheckin

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Serializes read-modify-write operations, including writers outside the Activity. */
internal class DocumentStore(
    private val readRaw: suspend () -> String?,
    private val writeRaw: suspend (String) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    private val readRecovery: (suspend () -> String?)? = null,
    private val writeWithRecovery: (suspend (String, String?) -> Unit)? = null,
) {
    private val mutex = Mutex()
    private val changed = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val changes = changed.asSharedFlow()

    @Volatile private var cachedRaw: String? = null
    @Volatile private var cachedState: JSONObject? = null
    @Volatile var revision: Long = 0L
        private set

    suspend fun read(): String? = mutex.withLock { readRaw() }

    /** Returns a copy of the parsed state, reusing the cache when the raw DB string is unchanged. */
    suspend fun readParsed(): Pair<JSONObject, Long> = mutex.withLock {
        val raw = readRaw()
        val state = withContext(Dispatchers.Default) {
            if (raw == null) {
                cachedRaw = null
                cachedState = null
                CheckinCore.emptyState()
            } else if (raw == cachedRaw && cachedState != null) {
                cachedState!!.copyJson()
            } else {
                CheckinCore.parseBackupDocument(raw).also {
                    cachedRaw = raw
                    cachedState = it.copyJson()
                }
            }
        }
        state to revision
    }

    suspend fun readRecovery(): String? = mutex.withLock {
        readRecovery?.invoke() ?: readRaw()?.let { raw ->
            runCatching { JSONObject(raw).optString("_recovery", "").ifEmpty { null } }.getOrNull()
        }
    }

    suspend fun <T> inspect(block: (String?) -> T): T = mutex.withLock {
        val raw = readRaw()
        withContext(Dispatchers.Default) { block(raw) }
    }

    suspend fun update(allowRecovery: Boolean = false, change: (JSONObject) -> JSONObject?): Boolean =
        updateState(allowRecovery, change) != null

    suspend fun updateState(
        allowRecovery: Boolean = false,
        change: (JSONObject) -> JSONObject?,
    ): Pair<JSONObject, Long>? {
        val resultPair = mutex.withLock {
            val raw = readRaw()
            val storedRecovery = if (allowRecovery && readRecovery != null) readRecovery.invoke() else null
            val payload = withContext(Dispatchers.Default) {
                val current = if (raw == null) {
                    CheckinCore.emptyState()
                } else if (raw == cachedRaw && cachedState != null) {
                    cachedState!!.copyJson()
                } else try {
                    CheckinCore.parseBackupDocument(raw)
                } catch (e: Exception) {
                    if (!allowRecovery) throw e
                    CheckinCore.emptyState()
                }
                if (allowRecovery && readRecovery != null && !current.has("_recovery") && !storedRecovery.isNullOrEmpty()) {
                    current.put("_recovery", storedRecovery)
                }
                val result = change(current) ?: return@withContext null
                val normalized = CheckinCore.normalizeState(result.put("upd", now()))
                val hasRecoveryChange = allowRecovery || result.has("_recovery")
                val nextRecovery = if (writeWithRecovery != null && hasRecoveryChange) {
                    normalized.optString("_recovery", "").ifEmpty { null }.also { normalized.remove("_recovery") }
                } else {
                    if (writeWithRecovery != null) normalized.remove("_recovery")
                    null
                }
                Triple(normalized, normalized.toString(), hasRecoveryChange to nextRecovery)
            } ?: return@withLock null
            val (normalized, serialized, recoveryMeta) = payload
            val (hasRecoveryChange, nextRecovery) = recoveryMeta
            if (writeWithRecovery != null && hasRecoveryChange) {
                val existing = if (allowRecovery) storedRecovery else readRecovery?.invoke()
                if (nextRecovery != existing) writeWithRecovery.invoke(serialized, nextRecovery)
                else writeRaw(serialized)
            } else {
                writeRaw(serialized)
            }
            cachedRaw = serialized
            cachedState = normalized
            val nextRev = ++revision
            normalized.copyJson() to nextRev
        }
        // Collectors may immediately call inspect()/readParsed(), which needs the same non-reentrant mutex.
        if (resultPair != null) changed.tryEmit(Unit)
        return resultPair
    }
}

/** Same date guard, StudyPlan.toggle and record timestamp for app and widget. */
internal fun editDayRecord(state: JSONObject, date: String, today: String, now: Long, block: (JSONObject) -> Unit): JSONObject {
    require(CheckinCore.validDate(date) && date <= today) { "未来日期只读" }
    val record = state.obj("days").optJSONObject(date) ?: StudyPlan.day()
    block(record)
    record.put("u", now)
    state.obj("days").put(date, record)
    return state
}

internal fun toggleDayTask(state: JSONObject, plan: StudyPlan, date: String, today: String, id: String, now: Long): JSONObject =
    editDayRecord(state, date, today, now) { plan.toggle(it, id) }
