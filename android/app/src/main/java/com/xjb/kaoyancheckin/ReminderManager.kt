package com.xjb.kaoyancheckin

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale

internal data class ReminderSettings(
    val enabled: Boolean = false,
    val hour: Int = DEFAULT_HOUR,
    val minute: Int = DEFAULT_MINUTE,
    val lastBackupNotifiedDate: String = "",
) {
    val formattedTime: String
        get() = String.format(Locale.ROOT, "%02d:%02d", hour, minute)

    companion object {
        const val DEFAULT_HOUR = 21
        const val DEFAULT_MINUTE = 0
    }
}

internal data class ReminderDecision(
    val notifyDaily: Boolean,
    val remainingMinimum: Int,
    val streak: Int,
    val notifyBackup: Boolean,
    val backupDaysAgo: Long?,
)

internal fun evaluateReminder(
    plan: StudyPlan,
    state: JSONObject,
    today: String,
    nowMillis: Long,
    lastBackupNotifiedDate: String,
): ReminderDecision {
    val beforePlan = today < plan.start
    val satisfied = plan.satisfied(today, state)
    val required = plan.minRequired(today, state)
    val done = plan.minCount(today, state)
    val remaining = (required - done).coerceAtLeast(1)
    val streak = plan.streak(state, today)
    val notifyDaily = !beforePlan && !satisfied

    val needsBackup = CheckinCore.needsBackup(state, nowMillis)
    val cooledDown = !CheckinCore.validDate(lastBackupNotifiedDate) ||
        ChronoUnit.DAYS.between(LocalDate.parse(lastBackupNotifiedDate), LocalDate.parse(today)) >= BACKUP_NOTIFY_INTERVAL_DAYS
    val lastBackup = state.optLong("bk")
    val backupDaysAgo = if (lastBackup > 0L) {
        val backupDate = Instant.ofEpochMilli(lastBackup).atZone(CheckinCore.shanghai).toLocalDate()
        ChronoUnit.DAYS.between(backupDate, LocalDate.parse(today)).coerceAtLeast(0L)
    } else null

    return ReminderDecision(
        notifyDaily = notifyDaily,
        remainingMinimum = remaining,
        streak = streak,
        notifyBackup = needsBackup && cooledDown,
        backupDaysAgo = backupDaysAgo,
    )
}

internal fun nextDailyReminderMillis(
    now: Instant,
    hour: Int,
    minute: Int,
    zone: ZoneId = CheckinCore.shanghai,
): Long {
    val zoned = now.atZone(zone)
    val safeHour = hour.coerceIn(0, 23)
    val safeMinute = minute.coerceIn(0, 59)
    val todayTarget = zoned.toLocalDate().atTime(safeHour, safeMinute).atZone(zone)
    val target = if (todayTarget.isAfter(zoned)) todayTarget else todayTarget.plusDays(1)
    return target.toInstant().toEpochMilli()
}

private const val BACKUP_NOTIFY_INTERVAL_DAYS = 7L

/** Local device-only reminder preferences; deliberately excluded from study JSON backups. */
internal class ReminderRepository(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    fun load(): ReminderSettings = ReminderSettings(
        enabled = preferences.getBoolean(KEY_ENABLED, false),
        hour = preferences.getInt(KEY_HOUR, ReminderSettings.DEFAULT_HOUR).coerceIn(0, 23),
        minute = preferences.getInt(KEY_MINUTE, ReminderSettings.DEFAULT_MINUTE).coerceIn(0, 59),
        lastBackupNotifiedDate = preferences.getString(KEY_LAST_BACKUP_NOTIFIED, "").orEmpty(),
    )

    fun save(settings: ReminderSettings) {
        preferences.edit()
            .putBoolean(KEY_ENABLED, settings.enabled)
            .putInt(KEY_HOUR, settings.hour.coerceIn(0, 23))
            .putInt(KEY_MINUTE, settings.minute.coerceIn(0, 59))
            .putString(KEY_LAST_BACKUP_NOTIFIED, settings.lastBackupNotifiedDate)
            .apply()
    }

    fun markBackupNotified(date: String) {
        preferences.edit().putString(KEY_LAST_BACKUP_NOTIFIED, date).commit()
    }

    fun markTimerNotifiedIfNeeded(sessionId: Long): Boolean {
        if (sessionId == 0L) return true
        if (preferences.getLong(KEY_LAST_TIMER_NOTIFIED_SESSION, 0L) == sessionId) return false
        preferences.edit().putLong(KEY_LAST_TIMER_NOTIFIED_SESSION, sessionId).apply()
        return true
    }

    companion object {
        internal const val PREFERENCES = "reminder_prefs"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_HOUR = "hour"
        private const val KEY_MINUTE = "minute"
        private const val KEY_LAST_BACKUP_NOTIFIED = "last_backup_notified"
        private const val KEY_LAST_TIMER_NOTIFIED_SESSION = "last_timer_notified_session"
    }
}

internal object CheckinNotifications {
    const val CHANNEL_REMINDER = "daily_reminder"
    const val CHANNEL_TIMER = "focus_timer"
    const val NOTIFICATION_DAILY = 1001
    const val NOTIFICATION_BACKUP = 1002
    const val NOTIFICATION_TIMER = 1003

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val reminder = NotificationChannel(CHANNEL_REMINDER, "打卡与备份提醒", NotificationManager.IMPORTANCE_DEFAULT)
        val timer = NotificationChannel(CHANNEL_TIMER, "专注计时完成", NotificationManager.IMPORTANCE_HIGH)
        manager.createNotificationChannel(reminder)
        manager.createNotificationChannel(timer)
    }

    fun hasPermission(context: Context): Boolean {
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        return granted && NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private fun openTodayPendingIntent(context: Context, requestCode: Int): PendingIntent =
        PendingIntent.getActivity(
            context,
            requestCode,
            CheckinWidget.openTodayIntent(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    fun notifyDaily(context: Context, remainingMinimum: Int, streak: Int) {
        if (!hasPermission(context)) return
        ensureChannels(context)
        val body = if (streak > 0) {
            "今日最低线还差 $remainingMinimum 项，已完成连续 $streak 天"
        } else {
            "今日最低线还差 $remainingMinimum 项"
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_REMINDER)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle("今日最低线未完成")
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(openTodayPendingIntent(context, NOTIFICATION_DAILY))
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_DAILY, notification) }
    }

    fun notifyBackup(context: Context, daysAgo: Long?) {
        if (!hasPermission(context)) return
        ensureChannels(context)
        val body = if (daysAgo == null) "尚未导出过 JSON 备份，建议前往设置备份" else "已 $daysAgo 天未导出备份，建议前往设置备份"
        val notification = NotificationCompat.Builder(context, CHANNEL_REMINDER)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle("记得备份学习记录")
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(openTodayPendingIntent(context, NOTIFICATION_BACKUP))
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_BACKUP, notification) }
    }

    fun notifyTimerFinished(context: Context, subject: String, minutes: Int) {
        if (!hasPermission(context)) return
        ensureChannels(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_TIMER)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle("$subject $minutes 分钟计时完成")
            .setContentText("点击返回今日页计入学习时长")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openTodayPendingIntent(context, NOTIFICATION_TIMER))
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_TIMER, notification) }
    }
}

internal object ReminderScheduler {
    const val ACTION_DAILY_REMINDER = "com.xjb.kaoyancheckin.DAILY_REMINDER"
    const val ACTION_TIMER_FINISHED = "com.xjb.kaoyancheckin.TIMER_FINISHED"
    const val EXTRA_SESSION_ID = "session_id"
    const val EXTRA_SUBJECT = "subject"
    const val EXTRA_MINUTES = "minutes"

    private const val REQUEST_DAILY = 2001
    private const val REQUEST_TIMER = 2002

    private fun dailyPendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_DAILY,
        Intent(context, ReminderReceiver::class.java).setAction(ACTION_DAILY_REMINDER),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun timerPendingIntent(context: Context, sessionId: Long = 0L, subject: String = "", minutes: Int = 0): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            REQUEST_TIMER,
            Intent(context, ReminderReceiver::class.java)
                .setAction(ACTION_TIMER_FINISHED)
                .putExtra(EXTRA_SESSION_ID, sessionId)
                .putExtra(EXTRA_SUBJECT, subject)
                .putExtra(EXTRA_MINUTES, minutes),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun scheduleExact(context: Context, triggerAtMillis: Long, pending: PendingIntent) {
        val alarm = context.getSystemService(AlarmManager::class.java) ?: return
        try {
            alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pending)
        } catch (_: SecurityException) {
            alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pending)
        }
    }

    fun scheduleDaily(context: Context, settings: ReminderSettings = ReminderRepository(context).load(), now: Instant = Instant.now()) {
        if (!settings.enabled) {
            cancelDaily(context)
            return
        }
        val triggerAt = nextDailyReminderMillis(now, settings.hour, settings.minute)
        scheduleExact(context, triggerAt, dailyPendingIntent(context))
    }

    fun cancelDaily(context: Context) {
        context.getSystemService(AlarmManager::class.java)?.cancel(dailyPendingIntent(context))
    }

    fun scheduleTimerEnd(context: Context, triggerAtWallMillis: Long, sessionId: Long, subject: String, minutes: Int) {
        scheduleExact(context, triggerAtWallMillis, timerPendingIntent(context, sessionId, subject, minutes))
    }

    fun cancelTimerEnd(context: Context) {
        context.getSystemService(AlarmManager::class.java)?.cancel(timerPendingIntent(context))
    }

    fun rescheduleAll(context: Context) {
        val reminderSettings = ReminderRepository(context).load()
        if (reminderSettings.enabled) scheduleDaily(context, reminderSettings) else cancelDaily(context)
        val timer = FocusTimerRepository(context).load()
        if (timer.active && timer.isRunning && timer.mode == TimerMode.COUNTDOWN) {
            val remaining = timer.remainingCountdownMillis(
                nowElapsed = android.os.SystemClock.elapsedRealtime(),
                nowWall = System.currentTimeMillis(),
            )
            if (remaining > 0L) {
                scheduleTimerEnd(context, System.currentTimeMillis() + remaining, timer.sessionId, timer.subject, timer.targetMinutes)
            } else {
                cancelTimerEnd(context)
                if (ReminderRepository(context).markTimerNotifiedIfNeeded(timer.sessionId)) {
                    CheckinNotifications.notifyTimerFinished(context, timer.subject, timer.targetMinutes)
                }
            }
        } else {
            cancelTimerEnd(context)
        }
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ReminderScheduler.ACTION_DAILY_REMINDER -> handleDaily(context)
            ReminderScheduler.ACTION_TIMER_FINISHED -> handleTimerFinished(context, intent)
        }
    }

    private fun handleDaily(context: Context) {
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                withTimeoutOrNull(8_000L) {
                    val repo = ReminderRepository(context)
                    val settings = repo.load()
                    if (!settings.enabled) return@withTimeoutOrNull
                    val today = CheckinCore.today()
                    val nowMillis = System.currentTimeMillis()
                    runCatching {
                        val raw = CheckinRepository.get(context).read()
                        val state = if (raw == null) CheckinCore.emptyState() else CheckinCore.parseBackupDocument(raw)
                        val plan = StudyPlan.cached(context)
                        val decision = evaluateReminder(plan, state, today, nowMillis, settings.lastBackupNotifiedDate)
                        if (decision.notifyDaily) {
                            CheckinNotifications.notifyDaily(context, decision.remainingMinimum, decision.streak)
                        }
                        if (decision.notifyBackup) {
                            CheckinNotifications.notifyBackup(context, decision.backupDaysAgo)
                            repo.markBackupNotified(today)
                        }
                    }
                    ReminderScheduler.scheduleDaily(context, repo.load())
                }
            } finally {
                pending.finish()
            }
        }
    }

    private fun handleTimerFinished(context: Context, intent: Intent) {
        val sessionId = intent.getLongExtra(ReminderScheduler.EXTRA_SESSION_ID, 0L)
        val timer = FocusTimerRepository(context).load()
        if (!timer.active || !timer.isRunning || timer.mode != TimerMode.COUNTDOWN) return
        if (sessionId != 0L && timer.sessionId != sessionId) return
        val subject = intent.getStringExtra(ReminderScheduler.EXTRA_SUBJECT)?.takeIf { it.isNotBlank() } ?: timer.subject
        val minutes = intent.getIntExtra(ReminderScheduler.EXTRA_MINUTES, timer.targetMinutes).coerceAtLeast(1)
        CheckinNotifications.notifyTimerFinished(context, subject, minutes)
    }
}

internal class ReminderViewModel(
    app: Application,
    private val schedule: (Context, ReminderSettings) -> Unit = { ctx, s -> ReminderScheduler.scheduleDaily(ctx, s) },
) : AndroidViewModel(app) {
    private val repository = ReminderRepository(app)
    var settings by mutableStateOf(repository.load())
        private set

    fun setEnabled(enabled: Boolean) {
        val updated = settings.copy(enabled = enabled)
        repository.save(updated)
        settings = updated
        schedule(getApplication(), updated)
    }

    fun setTime(hour: Int, minute: Int) {
        val updated = settings.copy(hour = hour.coerceIn(0, 23), minute = minute.coerceIn(0, 59))
        repository.save(updated)
        settings = updated
        if (updated.enabled) schedule(getApplication(), updated)
    }

    companion object {
        fun factory(app: Application): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(ReminderViewModel::class.java))
                @Suppress("UNCHECKED_CAST")
                return ReminderViewModel(app) as T
            }
        }
    }
}
