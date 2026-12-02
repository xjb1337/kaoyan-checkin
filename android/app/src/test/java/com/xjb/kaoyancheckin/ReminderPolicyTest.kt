package com.xjb.kaoyancheckin

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReminderPolicyTest {
    private val plan = StudyPlan(JSONObject(File("src/main/assets/plan.json").readText()))
    private lateinit var app: Application

    @Before fun reset() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences(ReminderRepository.PREFERENCES, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun skipsBeforePlanStartAndWhenTodayMinimumSatisfied() {
        val state = CheckinCore.emptyState()
        val beforeStart = evaluateReminder(
            plan = plan,
            state = state,
            today = "2026-10-30",
            nowMillis = Instant.parse("2026-10-30T13:00:00Z").toEpochMilli(),
            lastBackupNotifiedDate = "",
        )
        assertFalse(beforeStart.notifyDaily)
        assertFalse(beforeStart.notifyBackup)

        val today = "2026-11-10"
        val nowMillis = Instant.parse("2026-11-10T13:00:00Z").toEpochMilli()
        val unsatisfied = evaluateReminder(plan, state, today, nowMillis, "")
        assertTrue(unsatisfied.notifyDaily)
        assertEquals(2, unsatisfied.remainingMinimum)

        val day = StudyPlan.day()
        day.obj("t").put("words", true).put("drill", true)
        state.obj("days").put(today, day)
        val satisfied = evaluateReminder(plan, state, today, nowMillis, "")
        assertFalse(satisfied.notifyDaily)
        assertEquals(1, satisfied.streak)
    }

    @Test fun backupReminderRespectsWeeklyCooldown() {
        val state = CheckinCore.emptyState()
        val day = StudyPlan.day()
        day.obj("t").put("words", true)
        state.obj("days").put("2026-11-10", day)
        val nowMillis = Instant.parse("2026-11-15T13:00:00Z").toEpochMilli()

        val first = evaluateReminder(plan, state, "2026-11-15", nowMillis, "")
        assertTrue(first.notifyBackup)
        assertNull(first.backupDaysAgo)

        val throttled = evaluateReminder(plan, state, "2026-11-18", Instant.parse("2026-11-18T13:00:00Z").toEpochMilli(), "2026-11-15")
        assertFalse(throttled.notifyBackup)

        val afterWeek = evaluateReminder(plan, state, "2026-11-22", Instant.parse("2026-11-22T13:00:00Z").toEpochMilli(), "2026-11-15")
        assertTrue(afterWeek.notifyBackup)

        state.put("bk", Instant.parse("2026-11-20T04:00:00Z").toEpochMilli())
        val freshBackup = evaluateReminder(plan, state, "2026-11-22", Instant.parse("2026-11-22T13:00:00Z").toEpochMilli(), "")
        assertFalse(freshBackup.notifyBackup)
        assertEquals(2L, freshBackup.backupDaysAgo)
    }

    @Test fun nextDailyReminderUsesShanghaiTimezoneAndRollsToNextDay() {
        val before = ZonedDateTime.of(2026, 11, 10, 20, 30, 0, 0, CheckinCore.shanghai).toInstant()
        val sameDayMillis = nextDailyReminderMillis(before, 21, 0)
        assertEquals(
            ZonedDateTime.of(2026, 11, 10, 21, 0, 0, 0, CheckinCore.shanghai).toInstant().toEpochMilli(),
            sameDayMillis,
        )

        val exact = ZonedDateTime.of(2026, 11, 10, 21, 0, 0, 0, CheckinCore.shanghai).toInstant()
        val nextDayMillis = nextDailyReminderMillis(exact, 21, 0)
        assertEquals(
            ZonedDateTime.of(2026, 11, 11, 21, 0, 0, 0, CheckinCore.shanghai).toInstant().toEpochMilli(),
            nextDayMillis,
        )
    }

    @Test fun reminderRepositoryAndViewModelPersistLocally() {
        val repo = ReminderRepository(app)
        assertEquals(ReminderSettings(enabled = false, hour = 21, minute = 0), repo.load())

        val scheduled = mutableListOf<ReminderSettings>()
        val vm = ReminderViewModel(app, schedule = { _, s -> scheduled += s })
        vm.setEnabled(true)
        vm.setTime(22, 15)
        assertEquals(2, scheduled.size)
        assertEquals("22:15", repo.load().formattedTime)
        assertTrue(repo.load().enabled)

        repo.markBackupNotified("2026-11-15")
        assertEquals("2026-11-15", repo.load().lastBackupNotifiedDate)
    }
}
