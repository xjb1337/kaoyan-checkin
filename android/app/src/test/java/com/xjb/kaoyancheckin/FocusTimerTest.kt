package com.xjb.kaoyancheckin

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FocusTimerTest {
    private lateinit var app: Application

    @Before fun reset() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences(FocusTimerRepository.PREFERENCES, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun hoursRoundingAndClockFormatting() {
        assertEquals(0.5, millisToHours(30 * 60_000L), 0.0001)
        assertEquals(0.3, millisToHours(18 * 60_000L), 0.0001)
        assertEquals(0.02, millisToHours(60_000L), 0.0001)
        assertEquals("00:00", formatTimerClock(0L))
        assertEquals("25:00", formatTimerClock(25 * 60_000L))
        assertEquals("1:02:05", formatTimerClock((3600 + 125) * 1000L))
    }

    @Test fun stopEvaluationCoversTooShortNormalOver4HoursAndCountdownGrace() {
        val base = FocusTimerState(
            active = true,
            sessionId = 1L,
            subject = "西综",
            startDate = "2026-11-10",
            mode = TimerMode.STOPWATCH,
            accumulatedMillis = 0L,
            runningSinceElapsed = 1_000L,
            runningSinceWall = 100_000L,
        )
        assertEquals(TimerStopOutcome.TooShort, evaluateTimerStop(base, 1_000L + 59_000L, 100_000L + 59_000L))

        val normal = evaluateTimerStop(base, 1_000L + 36 * 60_000L, 100_000L + 36 * 60_000L) as TimerStopOutcome.AutoCommit
        assertEquals("2026-11-10", normal.startDate)
        assertEquals("西综", normal.subject)
        assertEquals(0.6, normal.hours, 0.0001)
        assertEquals(36, normal.minutes)

        val overFourHours = evaluateTimerStop(base, 1_000L + 5 * 3_600_000L, 100_000L + 5 * 3_600_000L) as TimerStopOutcome.NeedsConfirm
        assertEquals(240, overFourHours.suggestedMinutes)
        assertEquals(300, overFourHours.rawMinutes)

        val countdown = base.copy(mode = TimerMode.COUNTDOWN, targetMinutes = 25)
        val withinGrace = evaluateTimerStop(countdown, 1_000L + 26 * 60_000L, 100_000L + 26 * 60_000L) as TimerStopOutcome.AutoCommit
        assertEquals(25, withinGrace.minutes)
        assertEquals(0.42, withinGrace.hours, 0.0001)

        val overtime = evaluateTimerStop(countdown, 1_000L + 40 * 60_000L, 100_000L + 40 * 60_000L) as TimerStopOutcome.NeedsConfirm
        assertEquals(25, overtime.suggestedMinutes)
        assertEquals(40, overtime.rawMinutes)

        val rebooted = evaluateTimerStop(base, 500L, 100_000L + 30 * 60_000L) as TimerStopOutcome.NeedsConfirm
        assertEquals(30, rebooted.suggestedMinutes)
    }

    @Test fun viewModelPersistsAcrossPauseResumeAndPreservesStartDateAndCapGuard() {
        var elapsed = 10_000L
        var wall = 1_700_000_000_000L
        var scheduledCount = 0
        var cancelledCount = 0
        val vm = FocusTimerViewModel(
            app = app,
            elapsedClock = { elapsed },
            wallClock = { wall },
            scheduleCountdown = { _, _, _, _, _ -> scheduledCount++ },
            cancelCountdown = { cancelledCount++ },
        )

        vm.selectMode(TimerMode.COUNTDOWN, 45)
        vm.selectSubject("英语")
        vm.start("2026-11-10")
        assertEquals(1, scheduledCount)
        assertTrue(FocusTimerRepository(app).load().isRunning)

        elapsed += 15 * 60_000L
        wall += 15 * 60_000L
        vm.pause()
        assertEquals(1, cancelledCount)
        assertFalse(vm.state.isRunning)
        assertEquals(15 * 60_000L, vm.state.accumulatedMillis)

        elapsed += 10 * 60_000L
        wall += 10 * 60_000L
        vm.resume()
        assertEquals(2, scheduledCount)

        // Simulate crossing midnight while still running for another 15 minutes (30m total).
        elapsed += 15 * 60_000L
        wall += 15 * 60_000L

        // If the day is already at 24h cap (onCommit returns false), timer must NOT be discarded.
        vm.finish(onCommit = { _, _, _, _ -> false }, onTooShort = { fail("should not be too short") })
        assertTrue(vm.state.active)

        var committed: Triple<String, String, Double>? = null
        vm.finish(
            onCommit = { date, subject, hours, _ ->
                committed = Triple(date, subject, hours)
                true
            },
            onTooShort = { fail("should not be too short") },
        )
        assertFalse(vm.state.active)
        assertEquals(Triple("2026-11-10", "英语", 0.5), committed)
    }

    @Test fun clockAnomalyPersistsAfterDismissAndAsyncFailurePreservesSession() {
        var elapsed = 50_000L
        var wall = 1_700_000_000_000L
        val vm = FocusTimerViewModel(
            app = app,
            elapsedClock = { elapsed },
            wallClock = { wall },
            scheduleCountdown = { _, _, _, _, _ -> },
            cancelCountdown = { },
        )
        vm.start("2026-11-10", "西综")
        val firstSessionId = vm.state.sessionId

        // Simulate device reboot: elapsedRealtime resets below runningSinceElapsed.
        elapsed = 500L
        wall += 20 * 60_000L
        vm.finishAsync(onCommit = { _, _, _, _, cb -> cb(true) }, onTooShort = { fail("should require confirm") })
        assertNotNull(vm.pendingConfirm)
        assertTrue(vm.state.hasClockAnomaly)

        // Dismissing confirmation and tapping finish again must STILL require confirmation.
        vm.dismissConfirm()
        assertNull(vm.pendingConfirm)
        vm.finishAsync(onCommit = { _, _, _, _, _ -> fail("must not auto-commit anomalous session") }, onTooShort = { fail() })
        assertNotNull(vm.pendingConfirm)

        // Failed async DB write must NOT discard the active session.
        vm.confirmCommitAsync(20) { _, _, _, _, cb -> cb(false) }
        assertTrue(vm.state.active)

        // Successful async DB write discards the session.
        vm.confirmCommitAsync(20) { _, _, _, _, cb -> cb(true) }
        assertFalse(vm.state.active)

        // Starting again at the same/earlier wall clock must yield a strictly greater monotonic sessionId.
        wall -= 5_000L
        vm.start("2026-11-10", "英语")
        assertTrue(vm.state.sessionId > firstSessionId)
    }
}
