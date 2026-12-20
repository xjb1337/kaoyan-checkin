package com.xjb.kaoyancheckin

import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor

internal enum class TimerMode { STOPWATCH, COUNTDOWN }

internal data class FocusTimerState(
    val active: Boolean = false,
    val sessionId: Long = 0L,
    val subject: String = "西综",
    val startDate: String = "",
    val mode: TimerMode = TimerMode.STOPWATCH,
    val targetMinutes: Int = 25,
    val accumulatedMillis: Long = 0L,
    val runningSinceElapsed: Long? = null,
    val runningSinceWall: Long? = null,
    val hasClockAnomaly: Boolean = false,
) {
    val isRunning: Boolean get() = active && runningSinceElapsed != null

    fun computeElapsed(nowElapsed: Long, nowWall: Long): ElapsedResult {
        if (!active) return ElapsedResult(0L, false)
        val sinceElapsed = runningSinceElapsed ?: return ElapsedResult(accumulatedMillis.coerceAtLeast(0L), false)
        val elapsedDelta = nowElapsed - sinceElapsed
        val sinceWall = runningSinceWall
        if (elapsedDelta < 0L) {
            val wallDelta = if (sinceWall != null) nowWall - sinceWall else -1L
            return ElapsedResult((accumulatedMillis + wallDelta.coerceAtLeast(0L)).coerceAtLeast(0L), clockAnomaly = true)
        }
        if (sinceWall != null) {
            val wallDelta = nowWall - sinceWall
            if (wallDelta < 0L || abs(wallDelta - elapsedDelta) > CLOCK_DRIFT_TOLERANCE_MILLIS) {
                return ElapsedResult((accumulatedMillis + elapsedDelta).coerceAtLeast(0L), clockAnomaly = true)
            }
        }
        return ElapsedResult((accumulatedMillis + elapsedDelta).coerceAtLeast(0L), clockAnomaly = false)
    }

    fun remainingCountdownMillis(nowElapsed: Long, nowWall: Long): Long {
        if (mode != TimerMode.COUNTDOWN) return 0L
        val targetMillis = targetMinutes.coerceAtLeast(1) * 60_000L
        if (!active) return targetMillis
        return (targetMillis - computeElapsed(nowElapsed, nowWall).elapsedMillis).coerceAtLeast(0L)
    }

    fun displayMillis(nowElapsed: Long, nowWall: Long): Long = when {
        !active && mode == TimerMode.COUNTDOWN -> targetMinutes.coerceAtLeast(1) * 60_000L
        !active -> 0L
        mode == TimerMode.COUNTDOWN -> remainingCountdownMillis(nowElapsed, nowWall)
        else -> computeElapsed(nowElapsed, nowWall).elapsedMillis
    }

    fun isCountdownComplete(nowElapsed: Long, nowWall: Long): Boolean {
        if (!active || mode != TimerMode.COUNTDOWN) return false
        return computeElapsed(nowElapsed, nowWall).elapsedMillis >= targetMinutes.coerceAtLeast(1) * 60_000L
    }
}

internal data class ElapsedResult(val elapsedMillis: Long, val clockAnomaly: Boolean)

internal sealed interface TimerStopOutcome {
    data object TooShort : TimerStopOutcome
    data class AutoCommit(val subject: String, val startDate: String, val hours: Double, val minutes: Int) : TimerStopOutcome
    data class NeedsConfirm(
        val subject: String,
        val startDate: String,
        val suggestedMinutes: Int,
        val rawMinutes: Int,
        val reason: String,
    ) : TimerStopOutcome
}

internal const val MIN_COMMIT_MILLIS = 60_000L
internal const val MAX_AUTO_COMMIT_MILLIS = 4L * 3_600_000L
internal const val OVERTIME_CONFIRM_GRACE_MILLIS = 120_000L
internal const val CLOCK_DRIFT_TOLERANCE_MILLIS = 5L * 60_000L
internal val COUNTDOWN_PRESETS = listOf(25, 45, 60)

internal fun millisToHours(millis: Long): Double =
    floor((millis.coerceAtLeast(0L) / 3_600_000.0) * 100.0 + 0.5) / 100.0

internal fun formatTimerClock(millis: Long): String {
    val totalSeconds = millis.coerceAtLeast(0L) / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
    }
}

internal fun evaluateTimerStop(state: FocusTimerState, nowElapsed: Long, nowWall: Long): TimerStopOutcome {
    if (!state.active) return TimerStopOutcome.TooShort
    val (elapsed, anomaly) = state.computeElapsed(nowElapsed, nowWall)
    val rawMinutes = (elapsed / 60_000L).toInt().coerceAtLeast(0)
    if (anomaly || state.hasClockAnomaly) {
        val suggested = if (state.mode == TimerMode.COUNTDOWN) {
            state.targetMinutes.coerceIn(1, 240)
        } else {
            rawMinutes.coerceIn(1, 240)
        }
        return TimerStopOutcome.NeedsConfirm(
            subject = state.subject,
            startDate = state.startDate,
            suggestedMinutes = suggested,
            rawMinutes = rawMinutes,
            reason = "检测到设备重启或系统时间变动，请确认本次计入时长",
        )
    }
    if (state.mode == TimerMode.COUNTDOWN) {
        val targetMillis = state.targetMinutes.coerceAtLeast(1) * 60_000L
        if (elapsed >= targetMillis + OVERTIME_CONFIRM_GRACE_MILLIS) {
            return TimerStopOutcome.NeedsConfirm(
                subject = state.subject,
                startDate = state.startDate,
                suggestedMinutes = state.targetMinutes.coerceAtLeast(1),
                rawMinutes = rawMinutes,
                reason = "倒计时已结束一段时间，请确认实际计入时长",
            )
        }
        val effective = elapsed.coerceAtMost(targetMillis)
        if (effective < MIN_COMMIT_MILLIS) return TimerStopOutcome.TooShort
        val minutes = ((effective + 30_000L) / 60_000L).toInt().coerceAtLeast(1)
        return TimerStopOutcome.AutoCommit(state.subject, state.startDate, millisToHours(effective), minutes)
    }
    if (elapsed < MIN_COMMIT_MILLIS) return TimerStopOutcome.TooShort
    if (elapsed > MAX_AUTO_COMMIT_MILLIS) {
        return TimerStopOutcome.NeedsConfirm(
            subject = state.subject,
            startDate = state.startDate,
            suggestedMinutes = 240,
            rawMinutes = rawMinutes,
            reason = "单次计时超过 4 小时，请确认实际计入时长",
        )
    }
    val minutes = ((elapsed + 30_000L) / 60_000L).toInt().coerceAtLeast(1)
    return TimerStopOutcome.AutoCommit(state.subject, state.startDate, millisToHours(elapsed), minutes)
}

/** Local device-only timer snapshot so switching apps or process death preserves elapsed time. */
internal class FocusTimerRepository(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    fun load(): FocusTimerState {
        val modeName = preferences.getString(KEY_MODE, TimerMode.STOPWATCH.name)
        val mode = runCatching { TimerMode.valueOf(modeName ?: TimerMode.STOPWATCH.name) }.getOrDefault(TimerMode.STOPWATCH)
        val runningElapsed = if (preferences.contains(KEY_RUNNING_ELAPSED)) preferences.getLong(KEY_RUNNING_ELAPSED, 0L) else null
        val runningWall = if (preferences.contains(KEY_RUNNING_WALL)) preferences.getLong(KEY_RUNNING_WALL, 0L) else null
        return FocusTimerState(
            active = preferences.getBoolean(KEY_ACTIVE, false),
            sessionId = preferences.getLong(KEY_SESSION_ID, 0L),
            subject = preferences.getString(KEY_SUBJECT, "西综").orEmpty().ifBlank { "西综" },
            startDate = preferences.getString(KEY_START_DATE, "").orEmpty(),
            mode = mode,
            targetMinutes = preferences.getInt(KEY_TARGET_MINUTES, 25).coerceIn(1, 240),
            accumulatedMillis = preferences.getLong(KEY_ACCUMULATED, 0L).coerceAtLeast(0L),
            runningSinceElapsed = runningElapsed,
            runningSinceWall = runningWall,
            hasClockAnomaly = preferences.getBoolean(KEY_HAS_CLOCK_ANOMALY, false),
        )
    }

    fun nextSessionId(nowWall: Long): Long {
        val last = preferences.getLong(KEY_LAST_SESSION_ID, 0L)
        val next = maxOf(last + 1L, nowWall.coerceAtLeast(1L))
        preferences.edit().putLong(KEY_LAST_SESSION_ID, next).apply()
        return next
    }

    fun save(state: FocusTimerState) {
        preferences.edit().apply {
            putBoolean(KEY_ACTIVE, state.active)
            putLong(KEY_SESSION_ID, state.sessionId)
            putString(KEY_SUBJECT, state.subject)
            putString(KEY_START_DATE, state.startDate)
            putString(KEY_MODE, state.mode.name)
            putInt(KEY_TARGET_MINUTES, state.targetMinutes)
            putLong(KEY_ACCUMULATED, state.accumulatedMillis)
            putBoolean(KEY_HAS_CLOCK_ANOMALY, state.hasClockAnomaly)
            if (state.runningSinceElapsed != null) putLong(KEY_RUNNING_ELAPSED, state.runningSinceElapsed) else remove(KEY_RUNNING_ELAPSED)
            if (state.runningSinceWall != null) putLong(KEY_RUNNING_WALL, state.runningSinceWall) else remove(KEY_RUNNING_WALL)
        }.apply()
    }

    companion object {
        internal const val PREFERENCES = "focus_timer_prefs"
        private const val KEY_ACTIVE = "active"
        private const val KEY_SESSION_ID = "session_id"
        private const val KEY_LAST_SESSION_ID = "last_session_id"
        private const val KEY_SUBJECT = "subject"
        private const val KEY_START_DATE = "start_date"
        private const val KEY_MODE = "mode"
        private const val KEY_TARGET_MINUTES = "target_minutes"
        private const val KEY_ACCUMULATED = "accumulated"
        private const val KEY_RUNNING_ELAPSED = "running_elapsed"
        private const val KEY_RUNNING_WALL = "running_wall"
        private const val KEY_HAS_CLOCK_ANOMALY = "has_clock_anomaly"
    }
}

internal class FocusTimerViewModel(
    app: Application,
    private val elapsedClock: () -> Long = SystemClock::elapsedRealtime,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val scheduleCountdown: (Context, Long, Long, String, Int) -> Unit = { ctx, trigger, sid, subj, mins ->
        ReminderScheduler.scheduleTimerEnd(ctx, trigger, sid, subj, mins)
    },
    private val cancelCountdown: (Context) -> Unit = { ctx -> ReminderScheduler.cancelTimerEnd(ctx) },
) : AndroidViewModel(app) {
    private val repository = FocusTimerRepository(app)
    var state by mutableStateOf(repository.load())
        private set
    var pendingConfirm by mutableStateOf<TimerStopOutcome.NeedsConfirm?>(null)
        private set

    fun selectSubject(subject: String) {
        if (state.active || subject.isBlank()) return
        val updated = state.copy(subject = subject)
        repository.save(updated)
        state = updated
    }

    fun selectMode(mode: TimerMode, targetMinutes: Int = state.targetMinutes) {
        if (state.active) return
        val updated = state.copy(mode = mode, targetMinutes = targetMinutes.coerceIn(1, 240))
        repository.save(updated)
        state = updated
    }

    fun start(today: String, subject: String = state.subject) {
        if (state.active) return
        val nowElapsed = elapsedClock()
        val nowWall = wallClock()
        val sessionId = repository.nextSessionId(nowWall)
        val updated = state.copy(
            active = true,
            sessionId = sessionId,
            subject = subject.ifBlank { "西综" },
            startDate = today,
            accumulatedMillis = 0L,
            runningSinceElapsed = nowElapsed,
            runningSinceWall = nowWall,
            hasClockAnomaly = false,
        )
        repository.save(updated)
        state = updated
        pendingConfirm = null
        if (updated.mode == TimerMode.COUNTDOWN) {
            scheduleCountdown(
                getApplication(),
                nowWall + updated.targetMinutes * 60_000L,
                sessionId,
                updated.subject,
                updated.targetMinutes,
            )
        }
    }

    fun pause() {
        if (!state.isRunning) return
        val (elapsed, anomaly) = state.computeElapsed(elapsedClock(), wallClock())
        val updated = state.copy(
            accumulatedMillis = elapsed,
            runningSinceElapsed = null,
            runningSinceWall = null,
            hasClockAnomaly = state.hasClockAnomaly || anomaly,
        )
        repository.save(updated)
        state = updated
        cancelCountdown(getApplication())
    }

    fun resume() {
        if (!state.active || state.isRunning) return
        val nowElapsed = elapsedClock()
        val nowWall = wallClock()
        val updated = state.copy(
            runningSinceElapsed = nowElapsed,
            runningSinceWall = nowWall,
        )
        repository.save(updated)
        state = updated
        if (updated.mode == TimerMode.COUNTDOWN) {
            val remaining = updated.remainingCountdownMillis(nowElapsed, nowWall)
            if (remaining > 0L) {
                scheduleCountdown(getApplication(), nowWall + remaining, updated.sessionId, updated.subject, updated.targetMinutes)
            }
        }
    }

    fun discard() {
        val updated = state.copy(
            active = false,
            sessionId = 0L,
            startDate = "",
            accumulatedMillis = 0L,
            runningSinceElapsed = null,
            runningSinceWall = null,
            hasClockAnomaly = false,
        )
        repository.save(updated)
        state = updated
        pendingConfirm = null
        cancelCountdown(getApplication())
    }

    fun finish(
        onCommit: (date: String, subject: String, hours: Double, minutes: Int) -> Boolean,
        onTooShort: () -> Unit,
    ) {
        if (!state.active) return
        val nowElapsed = elapsedClock()
        val nowWall = wallClock()
        when (val outcome = evaluateTimerStop(state, nowElapsed, nowWall)) {
            TimerStopOutcome.TooShort -> {
                discard()
                onTooShort()
            }
            is TimerStopOutcome.AutoCommit -> {
                if (onCommit(outcome.startDate, outcome.subject, outcome.hours, outcome.minutes)) {
                    discard()
                }
            }
            is TimerStopOutcome.NeedsConfirm -> {
                if (state.isRunning) pause() else cancelCountdown(getApplication())
                pendingConfirm = outcome
            }
        }
    }

    fun confirmCommit(
        minutes: Int,
        onCommit: (date: String, subject: String, hours: Double, minutes: Int) -> Boolean,
    ) {
        val pending = pendingConfirm ?: return
        val safeMinutes = minutes.coerceIn(1, 24 * 60)
        if (onCommit(pending.startDate, pending.subject, millisToHours(safeMinutes * 60_000L), safeMinutes)) {
            discard()
        }
    }

    fun finishAsync(
        onCommit: (date: String, subject: String, hours: Double, minutes: Int, onResult: (Boolean) -> Unit) -> Unit,
        onTooShort: () -> Unit,
    ) {
        if (!state.active) return
        val nowElapsed = elapsedClock()
        val nowWall = wallClock()
        when (val outcome = evaluateTimerStop(state, nowElapsed, nowWall)) {
            TimerStopOutcome.TooShort -> {
                discard()
                onTooShort()
            }
            is TimerStopOutcome.AutoCommit -> {
                if (state.isRunning) pause() else cancelCountdown(getApplication())
                val sid = state.sessionId
                onCommit(outcome.startDate, outcome.subject, outcome.hours, outcome.minutes) { ok ->
                    if (ok && state.active && state.sessionId == sid) discard()
                }
            }
            is TimerStopOutcome.NeedsConfirm -> {
                if (state.isRunning) pause() else cancelCountdown(getApplication())
                pendingConfirm = outcome
            }
        }
    }

    fun confirmCommitAsync(
        minutes: Int,
        onCommit: (date: String, subject: String, hours: Double, minutes: Int, onResult: (Boolean) -> Unit) -> Unit,
    ) {
        val pending = pendingConfirm ?: return
        val safeMinutes = minutes.coerceIn(1, 24 * 60)
        val sid = state.sessionId
        onCommit(pending.startDate, pending.subject, millisToHours(safeMinutes * 60_000L), safeMinutes) { ok ->
            if (ok && state.active && state.sessionId == sid) discard()
        }
    }

    fun dismissConfirm() {
        pendingConfirm = null
    }

    companion object {
        fun factory(app: Application): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(FocusTimerViewModel::class.java))
                @Suppress("UNCHECKED_CAST")
                return FocusTimerViewModel(app) as T
            }
        }
    }
}
