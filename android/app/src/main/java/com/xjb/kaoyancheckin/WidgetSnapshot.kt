package com.xjb.kaoyancheckin

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

data class WidgetTask(val id: String, val label: String, val done: Boolean, val minimum: Boolean = false)
data class WidgetSnapshot(
    val date: String, val tasks: List<WidgetTask>, val completed: Int, val required: Int,
    val satisfied: Boolean, val streak: Int, val beforePlan: Boolean, val daysToStart: Long? = null,
    val totalDone: Int = tasks.count { it.done }, val totalTasks: Int = tasks.size,
    val daysToExam: Long? = null, val todayHours: Double = 0.0,
)

/** Presentation only: achievement, counts and streak stay in StudyPlan. */
internal fun widgetSnapshot(plan: StudyPlan, state: JSONObject, today: String): WidgetSnapshot {
    val phase = plan.phase(today, state)
    val all = plan.tasks(today, state, today)
    val flexible = phase.optInt("fs") == 1
    val minimumIds = phase.arr("tasks").values().filterIsInstance<JSONObject>()
        .filter { it.optInt("min") == 1 }.map { it.getString("id") }.toSet()
    val ordered = if (flexible) all else all.sortedByDescending { it.id in minimumIds }
    val record = state.obj("days").optJSONObject(today)
    val beforePlan = today < plan.start
    val examDays = runCatching {
        ChronoUnit.DAYS.between(LocalDate.parse(today), LocalDate.parse(plan.exam(state)))
    }.getOrNull()
    return WidgetSnapshot(
        today, ordered.map { WidgetTask(it.id, it.label, plan.isDone(record, it.id), !flexible && it.id in minimumIds) },
        plan.minCount(today, state), plan.minRequired(today, state),
        plan.satisfied(today, state), plan.streak(state, today), beforePlan,
        if (beforePlan) ChronoUnit.DAYS.between(LocalDate.parse(today), LocalDate.parse(plan.start)) else null,
        all.count { plan.isDone(record, it.id) }, all.size,
        daysToExam = examDays,
        todayHours = record?.optDouble("h", 0.0) ?: 0.0,
    )
}

internal fun nextShanghaiMidnight(now: Instant): Instant =
    now.atZone(CheckinCore.shanghai).toLocalDate().plusDays(1).atStartOfDay(CheckinCore.shanghai).toInstant()
