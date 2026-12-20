package com.xjb.kaoyancheckin

import android.content.ClipData
import android.content.ClipboardManager
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xjb.kaoyancheckin.ui.theme.webColors
import kotlinx.coroutines.delay
import org.json.JSONObject
import kotlin.math.roundToInt

internal data class WeekStats(val rate: Int, val days: Int, val elapsed: Int, val hours: Double, val target: Double)

// Presentation-only equivalents of the web's weekRate/weekStats, using existing plan and records.
internal fun weekStats(plan: StudyPlan, state: JSONObject, today: String, week: String): WeekStats {
    var completed = 0
    var total = 0
    var met = 0
    var elapsed = 0
    var hours = 0.0
    var target = 0.0
    for (i in 0..6) {
        val date = StudyPlan.addDays(week, i.toLong())
        if (date > today) break
        val record = state.obj("days").optJSONObject(date)
        val all = plan.tasks(date, state, today)
        val phase = plan.phase(date, state)
        val minimumIds = phase.arr("tasks").values().filterIsInstance<JSONObject>().filter { it.optInt("min") == 1 }.map { it.optString("id") }.toSet()
        val tasks = if (phase.optInt("fs") == 1) all else all.filter { it.id in minimumIds }
        total += tasks.size
        completed += tasks.count { plan.isDone(record, it.id) }
        if (date < plan.start && record == null) continue
        elapsed++
        if (plan.satisfied(date, state)) met++
        hours += record?.optDouble("h", 0.0) ?: 0.0
        target += plan.goalHours(date, state, today)
    }
    return WeekStats(if (total == 0) 0 else (completed * 100.0 / total).roundToInt(), met, elapsed, hours, target)
}

// Web vToday: .daynav, backup reminder, .minline, task list, hours, review and stage details.
@Composable
internal fun TodayScreen(
    model: CheckinViewModel,
    timer: FocusTimerViewModel,
    openStudyPlan: () -> Unit,
    openForecast: () -> Unit,
) {
    val state = model.state
    val date = model.selected
    val today = model.today
    val record = remember(state, date) { state.obj("days").optJSONObject(date) ?: StudyPlan.day() }
    val phase = remember(model.plan, state, date, today) { model.plan.phase(date, state) }
    val enabled = date <= model.today && model.loadError.isEmpty()
    val isToday = date == model.today
    val tasks = remember(model.plan, state, date, today) { model.plan.tasks(date, state, today) }
    val nextDate = StudyPlan.nextWithinLimit(date, model.today, 1)
    var deleteTarget by remember(date) { mutableStateOf<String?>(null) }
    DateNav(date, { model.selected = StudyPlan.addDays(date, -1) }, { nextDate?.let { model.selected = it } },
        { model.selected = model.today }, "今天", isToday, true, canGoNext = nextDate != null, maxDate = model.today,
        status = when {
            date > model.today -> "预览"
            !isToday -> "补记"
            else -> null
        },
        statusColor = if (date > model.today) webColors.accent else webColors.orange,
        statusBackground = if (date > model.today) webColors.chipBlue else webColors.chipOrange,
    ) {
        if (it <= model.today) model.selected = it
    }
    if (model.today < model.plan.start) Banner("🎯 开营 ${shortDate(model.plan.start)} · 还有 ${daysBetween(model.today, model.plan.start)} 天", "info")
    val maximum = remember(model.plan, state, date) { model.plan.minRequired(date, state) }
    val met = remember(model.plan, state, date, today) { model.plan.satisfied(date, state) }
    val past = date < model.today
    val minDone = remember(model.plan, state, date) { model.plan.minCount(date, state) }
    val doneTasks = remember(model.plan, record, tasks) { tasks.count { model.plan.isDone(record, it.id) } }
    val todayHours = record.optDouble("h", 0.0)
    val goalHours = remember(model.plan, state, date, today) { model.plan.goalHours(date, state, today) }
    if (date >= model.plan.start && date <= model.today && tasks.isNotEmpty()) {
        val streak = remember(model.plan, state, date) { model.plan.streak(state, date) }
        TodayHeroCard(
            phaseName = phase.optString("name"),
            taskLabel = if (isToday) "今日任务" else "当天任务",
            streak = streak,
            minDone = minDone,
            minRequired = maximum,
            met = met,
            doneTasks = doneTasks,
            totalTasks = tasks.size,
            todayHours = todayHours,
            goalHours = goalHours,
            openStudyPlan = openStudyPlan.takeIf { isToday && enabled && today < model.plan.exam(state) },
        )
    }
    when {
        date < model.plan.start || date > model.today -> Unit
        model.plan.isMakeup(date, state) -> Banner("🩹 已用补签卡保住这天（本月还剩 ${model.plan.makeupLeft(date.take(7), state)} 张）", "ok")
        past && !met -> {
            Banner("最低完成线 $minDone/$maximum", "warn") {
                Chip("未达标", webColors.red, webColors.chipRed)
                if (phase.optInt("fs") != 1 && model.plan.makeupLeft(date.take(7), state) > 0)
                    WebButton("🩹 用补签卡", { model.makeup(date) }, enabled = enabled)
            }
        }
    }
    val minBadge = when {
        date < model.plan.start || date > model.today -> null
        met -> "保底已达标"
        else -> "最低线 $minDone/$maximum"
    }
    Section(
        "${if (isToday) "今日任务" else "当天任务"} $doneTasks/${tasks.size}",
        badge = minBadge,
    ) {
        if (tasks.isEmpty() && date < model.plan.start) {
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CalendarIcon()
                Text(shortDate(model.plan.start), color = webColors.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Chip("开营", webColors.accent, webColors.chipBlue)
            }
        }
        val haptic = LocalHapticFeedback.current
        val (minimumIds, minimumTasks, optionalTasks) = remember(phase, tasks) {
            val mins = phase.arr("tasks").values().filterIsInstance<JSONObject>()
                .filter { it.optInt("min") == 1 }.map { it.optString("id") }.toSet()
            Triple(mins, tasks.filter { it.id in mins }, tasks.filterNot { it.id in mins })
        }
        @Composable
        fun renderTask(task: StudyTask) {
            val deletable = task.id.startsWith("c:") || task.id.startsWith("r:")
            val quickHour: (@Composable RowScope.() -> Unit)? = if (enabled && date <= model.today && task.tag in listOf("西综", "英语")) {
                {
                    val currentHours = record.obj("sh").optDouble(task.tag, 0.0)
                    Box(Modifier.heightIn(min = 48.dp)
                        .clip(CircleShape)
                        .background(webColors.chipBlue)
                        .clickable(role = Role.Button) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            model.adjustHours(date, task.tag, 0.5)
                        }
                        .semantics { contentDescription = "${task.tag}增加0.5小时" }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center) {
                        Text("${hours(currentHours)}h · +0.5h", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = webColors.accent)
                    }
                }
            } else null
            TaskRow(task.label, model.plan.isDone(record, task.id), enabled, task.tag, task.id in minimumIds,
                minimum = task.id in minimumIds,
                onDelete = if (deletable) ({ deleteTarget = task.id }) else null,
                trailing = quickHour) {
                model.toggleTask(date, task.id)
            }
            if (task.id == "words") {
                Column(Modifier.fillMaxWidth().padding(start = 32.dp, top = 4.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        listOf("n" to "新词", "r" to "复习").forEach { (field, label) ->
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(label, fontSize = 12.sp, color = webColors.sub)
                                val count = record.obj("w").optInt(field, 0)
                                AutoSaveInput(model, DraftField.Words(date, field), if (count == 0) "" else count.toString(),
                                    "$label 数量", Modifier.fillMaxWidth(), enabled = enabled, integer = true)
                                if (enabled && date <= model.today) {
                                    val increments = if (field == "n") listOf(20, 40) else listOf(40, 80)
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        increments.forEach { delta ->
                                            Box(Modifier.heightIn(min = 48.dp)
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(webColors.bg)
                                                .border(1.dp, webColors.line, RoundedCornerShape(6.dp))
                                                .clickable(role = Role.Button) {
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    model.adjustWords(date, field, delta)
                                                }
                                                .semantics { contentDescription = "$label 增加 $delta" }
                                                .padding(horizontal = 10.dp, vertical = 6.dp),
                                                contentAlignment = Alignment.Center) {
                                                Text("+$delta", fontSize = 11.5.sp, color = webColors.sub, fontWeight = FontWeight.Medium)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        minimumTasks.forEach { renderTask(it) }
        if (minimumTasks.isNotEmpty() && optionalTasks.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("其他任务", Modifier.weight(1f), color = webColors.sub, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Chip("可选", webColors.sub, webColors.bg)
            }
        }
        optionalTasks.forEach { renderTask(it) }
        val existingCustomNames = remember(tasks) {
            tasks.filter { it.id.startsWith("r:") || it.id.startsWith("c:") }.map { it.label }.toSet()
        }
        AddField("加一条临时任务…", enabled, draftKey = "custom-$date", validate = { name ->
            if (name in existingCustomNames) "当天已有同名任务" else null
        }) { model.addCustomTask(date, it) }
    }
    val needsBackup = remember(state, today) { CheckinCore.needsBackup(state, System.currentTimeMillis()) }
    if (needsBackup) {
        Banner("记得备份到手机外", "info") { WebButton("去备份", { model.page = 3 }) }
    }
    if (isToday && model.loadError.isEmpty()) {
        val summary = rememberTodayForecast(model.plan, state, today)
        if (summary.isNotEmpty()) ForecastGlance(summary, openForecast)
    }
    Section("学习时长 · 按科目记录") {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Text(hours(record.optDouble("h", 0.0)), fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, color = webColors.text)
            Text("小时 / 日目标 ${hours(model.plan.goalHours(date, state, model.today))}h", Modifier.padding(bottom = 4.dp), fontSize = 13.sp, color = webColors.sub)
        }
        Spacer(Modifier.height(12.dp))
        val defaultSubjects = remember { listOf("西综", "英语", "政治", "其他") }
        val subjects = remember(record) { (defaultSubjects + record.obj("sh").namesList()).distinct() }
        FocusTimerPanel(model, timer, subjects, date, isToday, enabled)
        Spacer(Modifier.height(10.dp))
        subjects.forEach { subject ->
            val current = record.obj("sh").optDouble(subject, 0.0)
            val isCustomSubject = subject !in defaultSubjects
            // Keep the stored precision in the editable field; only the summary rounds to one decimal.
            Divider()
            Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(subject, Modifier.weight(1f), fontSize = 14.sp, color = webColors.text)
                if (isCustomSubject && current == 0.0) {
                    WebButton("✕", {
                        model.clearDraft(DraftField.Hours(date, subject))
                        model.editDay(date) { day -> day.obj("sh").remove(subject) }
                    }, enabled = enabled, accessibilityLabel = "删除科目$subject")
                }
                WebButton("−", { model.adjustHours(date, subject, -.5) }, Modifier.width(44.dp), enabled,
                    hourButton = true, accessibilityLabel = "减少${subject}半小时")
                AutoSaveInput(model, DraftField.Hours(date, subject), current.toString(), "$subject 小时",
                    Modifier.widthIn(min = 76.dp, max = 96.dp), enabled = enabled, numeric = true, textAlign = TextAlign.Center)
                WebButton("＋", { model.adjustHours(date, subject, .5) }, Modifier.width(44.dp), enabled,
                    hourButton = true, accessibilityLabel = "增加${subject}半小时")
            }
        }
        AddField("添加其他科目", enabled, draftKey = "subject-$date") { subject ->
            if (subject in subjects) {
                model.notify("科目「$subject」已存在")
            } else {
                model.setHours(date, subject, 0.0)
            }
        }
    }
    val filledReviewCount = listOf("g", "s", "n").count { record.obj("rw").optString(it).isNotBlank() }
    var reviewExpanded by rememberSaveable(date) { mutableStateOf(filledReviewCount > 0) }
    Section {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp)
            .clickable(role = Role.Button) { reviewExpanded = !reviewExpanded }
            .semantics { stateDescription = if (reviewExpanded) "已展开" else "已折叠" },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("三问复盘", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = webColors.text)
            Chip(if (filledReviewCount > 0) "已填 $filledReviewCount/3" else "选填",
                if (filledReviewCount > 0) webColors.accent else webColors.sub,
                if (filledReviewCount > 0) webColors.chipBlue else webColors.bg)
            Text(if (reviewExpanded) "▾" else "▸", color = webColors.sub, fontSize = 14.sp)
        }
        if (reviewExpanded) {
            Spacer(Modifier.height(8.dp))
            listOf("g" to "今天最大的收获", "s" to "今天卡住的地方", "n" to "明天第一件事").forEachIndexed { index, (field, title) ->
                if (index > 0) Spacer(Modifier.height(8.dp))
                AutoSaveField(model, DraftField.DayReview(date, field), title, record.obj("rw").optString(field), enabled, placeholder = "…")
            }
        }
    }
    var stageExpanded by rememberSaveable { mutableStateOf(false) }
    Section {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp)
            .clickable(role = Role.Button) { stageExpanded = !stageExpanded }
            .semantics {
                contentDescription = if (stageExpanded) "收起阶段计划" else "展开阶段计划"
                stateDescription = if (stageExpanded) "已展开" else "已折叠"
            },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("阶段计划", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = webColors.text)
            Text(if (stageExpanded) "▾" else "▸", color = webColors.sub, fontSize = 14.sp)
        }
        if (stageExpanded && model.plan.focusSubject(date, state) != null) {
            Text(phase.getString("name"), fontWeight = FontWeight.Bold, color = webColors.text)
            Tip("日目标 ${hours(phase.optDouble("gh", 1.5))}h")
        } else if (stageExpanded) {
            val shownPhase = if (date < model.plan.start && (date >= model.today || state.obj("days").optJSONObject(date) == null))
                model.plan.data.arr("PHASES").getJSONObject(0) else phase
            val start = shownPhase.getString("s")
            val end = shownPhase.getString("e")
            val length = (daysBetween(start, end) + 1).coerceAtLeast(1)
            val passed = (daysBetween(start, date) + 1).coerceIn(0, length)
            val percent = (passed.toDouble() / length * 100).roundToInt()
            Text(shownPhase.getString("name"), fontWeight = FontWeight.Bold, color = webColors.text)
            Tip("$start ~ $end")
            Tip("${shownPhase.optString("desc")} · 已过 $percent% · 日目标 ${hours(shownPhase.optDouble("gh", 1.5))}h")
            Spacer(Modifier.height(10.dp))
            ProgressBar(percent / 100f)
        }
    }
    deleteTarget?.let { id ->
        ConfirmDialog("删除这条任务？", "只删除 $date 的当天记录，固定任务设置不会改变。",
            { deleteTarget = null }) {
            if (date == model.today && CheckinCore.today() != model.today) {
                model.resume()
                model.notify("日期已切换，请确认后再删除")
            } else {
                model.deleteCustomTask(date, id)
            }
        }
    }
    FocusTimerConfirmDialog(model, timer)
}

@Composable
private fun FocusTimerPanel(
    model: CheckinViewModel,
    timer: FocusTimerViewModel,
    subjects: List<String>,
    date: String,
    isToday: Boolean,
    enabled: Boolean,
) {
    val c = webColors
    val haptic = LocalHapticFeedback.current
    val timerState = timer.state
    if (!timerState.active && (!isToday || !enabled)) return
    val shape = RoundedCornerShape(12.dp)
    if (timerState.active) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        var complete by remember(timerState) {
            mutableStateOf(timerState.isCountdownComplete(SystemClock.elapsedRealtime(), System.currentTimeMillis()))
        }
        val modeLabel = if (timerState.mode == TimerMode.COUNTDOWN) "${timerState.targetMinutes} 分钟" else "正计时"
        Column(
            Modifier.fillMaxWidth().clip(shape).background(c.bg)
                .border(1.dp, if (complete) c.green else if (timerState.isRunning) c.accent else c.line, shape)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Chip(timerState.subject, c.accent, c.chipBlue)
                Chip(modeLabel, c.sub, c.card)
                if (complete) Chip("已完成", c.green, c.chipGreen)
                else if (!timerState.isRunning) Chip("已暂停", c.orange, c.chipOrange)
                if (timerState.startDate.isNotEmpty() && timerState.startDate != date) {
                    Chip(shortDate(timerState.startDate), c.sub, c.card)
                }
                Spacer(Modifier.weight(1f))
                FocusTimerClockRing(timerState, lifecycle) { isDone ->
                    if (isDone != complete) complete = isDone
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!complete) {
                    WebButton(
                        if (timerState.isRunning) "暂停" else "继续",
                        {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (timerState.isRunning) timer.pause() else timer.resume()
                        },
                        Modifier.weight(1f),
                        primary = !timerState.isRunning,
                    )
                }
                WebButton(
                    if (complete) "计入时长" else "结束并计入",
                    {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        timer.finishAsync(
                            onCommit = { startDate, subject, addedHours, minutes, onResult ->
                                model.recordTimerHoursAsync(startDate, subject, addedHours, minutes, onResult)
                            },
                            onTooShort = { model.notify("不足 1 分钟，未计入时长") },
                        )
                    },
                    Modifier.weight(1f),
                    enabled = model.loadError.isEmpty(),
                    primary = complete,
                )
                WebButton("放弃", { timer.discard() }, danger = true)
            }
        }
    } else {
        val selectedSubject = if (timerState.subject in subjects) timerState.subject else subjects.firstOrNull() ?: "西综"
        Column(
            Modifier.fillMaxWidth().clip(shape).background(c.bg).border(1.dp, c.line, shape).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TimerPill("正计时", timerState.mode == TimerMode.STOPWATCH) {
                    timer.selectMode(TimerMode.STOPWATCH)
                }
                COUNTDOWN_PRESETS.forEach { minutes ->
                    TimerPill("${minutes}m", timerState.mode == TimerMode.COUNTDOWN && timerState.targetMinutes == minutes) {
                        timer.selectMode(TimerMode.COUNTDOWN, minutes)
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    subjects.forEach { subject ->
                        TimerPill(subject, selectedSubject == subject) { timer.selectSubject(subject) }
                    }
                }
                WebButton("开始计时", {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    timer.start(model.today, selectedSubject)
                }, primary = true)
            }
        }
    }
}

/** Isolated 1-second ticker + compact progress ring so buttons and chips never recompose on tick. */
@Composable
private fun FocusTimerClockRing(
    timerState: FocusTimerState,
    lifecycle: Lifecycle,
    onCompleteChange: (Boolean) -> Unit,
) {
    val c = webColors
    var tick by remember(timerState.sessionId) { mutableLongStateOf(0L) }
    LaunchedEffect(timerState.isRunning, timerState.sessionId, lifecycle) {
        if (!timerState.isRunning) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                tick++
                delay(1_000L)
            }
        }
    }
    val nowElapsed = remember(tick, timerState) { SystemClock.elapsedRealtime() }
    val nowWall = remember(tick, timerState) { System.currentTimeMillis() }
    val complete = timerState.isCountdownComplete(nowElapsed, nowWall)
    LaunchedEffect(complete) { onCompleteChange(complete) }
    val display = timerState.displayMillis(nowElapsed, nowWall)
    val ringProgress = if (timerState.mode == TimerMode.COUNTDOWN) {
        val target = (timerState.targetMinutes.coerceAtLeast(1) * 60_000L).toFloat()
        (timerState.computeElapsed(nowElapsed, nowWall).elapsedMillis / target).coerceIn(0f, 1f)
    } else {
        ((display % 60_000L) / 60_000f).coerceIn(0f, 1f)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Canvas(Modifier.size(24.dp)) {
            val stroke = 3.dp.toPx()
            drawCircle(c.line, style = Stroke(stroke))
            drawArc(
                color = if (complete) c.green else c.accent,
                startAngle = -90f,
                sweepAngle = 360f * ringProgress,
                useCenter = false,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
        Text(
            formatTimerClock(display),
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            color = if (complete) c.green else c.text,
            style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
        )
    }
}

@Composable
private fun TimerPill(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = webColors
    val shape = RoundedCornerShape(9.dp)
    Box(
        Modifier.heightIn(min = 40.dp).clip(shape)
            .background(if (selected) c.chipBlue else c.card)
            .border(1.dp, if (selected) c.accent else c.line, shape)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontSize = 12.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) c.accent else c.sub,
            maxLines = 1,
        )
    }
}

@Composable
private fun FocusTimerConfirmDialog(model: CheckinViewModel, timer: FocusTimerViewModel) {
    val pending = timer.pendingConfirm ?: return
    var minutesInput by remember(pending) { mutableStateOf(pending.suggestedMinutes.toString()) }
    val parsed = minutesInput.trim().toIntOrNull()
    val valid = parsed != null && parsed in 1..(24 * 60)
    AlertDialog(
        onDismissRequest = { timer.dismissConfirm() },
        title = { Text("确认计时时长") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(pending.reason, color = webColors.sub, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip(pending.subject, webColors.accent, webColors.chipBlue)
                    Chip(pending.startDate, webColors.sub, webColors.bg)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WebInput(
                        minutesInput,
                        { minutesInput = it },
                        "分钟",
                        Modifier.weight(1f),
                        integer = true,
                        textAlign = TextAlign.Center,
                    )
                    Text("分钟", color = webColors.sub, fontSize = 14.sp)
                }
                if (minutesInput.isNotBlank() && !valid) {
                    Text("请输入 1–1440 的整数", color = webColors.red, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = {
                    parsed?.let { mins ->
                        timer.confirmCommitAsync(mins) { startDate, subject, addedHours, committedMins, onResult ->
                            model.recordTimerHoursAsync(startDate, subject, addedHours, committedMins, onResult)
                        }
                    }
                },
            ) { Text("计入时长") }
        },
        dismissButton = { TextButton(onClick = { timer.dismissConfirm() }) { Text("取消") } },
    )
}

@Composable
private fun TodayHeroCard(
    phaseName: String,
    taskLabel: String,
    streak: Int,
    minDone: Int,
    minRequired: Int,
    met: Boolean,
    doneTasks: Int,
    totalTasks: Int,
    todayHours: Double,
    goalHours: Double,
    openStudyPlan: (() -> Unit)?,
) {
    val c = webColors
    val gradient = Brush.linearGradient(listOf(c.blue, lerp(c.blue, Color.Black, 0.24f)))
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(gradient)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(phaseName, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text(if (met) "连续 $streak 天 · 今日保底已达标 ✓" else "连续 $streak 天", color = Color.White, fontSize = 12.sp)
            }
            if (openStudyPlan != null) {
                WebButton("调整计划", openStudyPlan, Modifier.heightIn(min = 48.dp))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                "$minDone/$minRequired" to "最低线",
                "$doneTasks/$totalTasks" to taskLabel,
                "${hours(todayHours)}/${hours(goalHours)}h" to "学习时长",
            ).forEach { (value, label) ->
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.14f))
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(value, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center)
                    Text(label, color = Color.White, fontSize = 12.sp, textAlign = TextAlign.Center)
                }
            }
        }
        val ratio = if (totalTasks == 0) 0f else (doneTasks.toFloat() / totalTasks).coerceIn(0f, 1f)
        Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.22f))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(ratio).background(Color.White, CircleShape))
        }
    }
}

@Composable
private fun ForecastGlance(items: List<ForecastSummaryItem>, openDetails: () -> Unit) {
    val c = webColors
    Column(
        Modifier.fillMaxWidth()
            .background(c.card, RoundedCornerShape(12.dp))
            .border(1.dp, c.line, RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = openDetails)
            .semantics { contentDescription = "查看学习进度预测" }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("学习预测", Modifier.weight(1f), color = c.sub, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text("详情 ›", color = c.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        val prioritized = remember(items) { items.sortedBy { if (it.tone == ForecastTone.BAD) 0 else 1 }.take(2) }
        prioritized.forEach { item ->
            val (color, background) = when (item.tone) {
                ForecastTone.GOOD -> c.green to c.chipGreen
                ForecastTone.BAD -> c.red to c.chipRed
                ForecastTone.NEUTRAL -> c.sub to c.bg
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(item.text, color = c.text, fontSize = 12.5.sp, lineHeight = 18.sp)
                }
                Chip(item.status, color, background)
            }
        }
    }
}

// Web vWeek: date navigation, weekly rate, must-do rows, flexible tasks and Sunday review.
@Composable
internal fun WeekScreen(model: CheckinViewModel) {
    val week = model.week
    val currentWeek = StudyPlan.monday(model.today)
    val record = remember(model.state, week) { model.state.obj("weeks").optJSONObject(week) ?: StudyPlan.week() }
    val enabled = week <= currentWeek && model.loadError.isEmpty()
    val stats = remember(model.plan, model.state, model.today, week) { weekStats(model.plan, model.state, model.today, week) }
    val nextWeek = StudyPlan.nextWithinLimit(week, currentWeek, 7)
    var confirmCopyGoals by remember(week) { mutableStateOf(false) }
    var deleteFlexTarget by remember(week) { mutableStateOf<Pair<Int, String>?>(null) }
    DateNav(week, { model.week = StudyPlan.addDays(week, -7) }, { nextWeek?.let { model.week = it } },
        { model.week = currentWeek }, "本周", week == currentWeek, false, canGoNext = nextWeek != null)
    if (!enabled) Banner("未来周目标仅供预览", "info")
    Section {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("本周最低线完成率", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = webColors.text)
            Text("${stats.rate}%", fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = webColors.accent)
        }
        Spacer(Modifier.height(10.dp))
        ProgressBar(stats.rate / 100f)
        Spacer(Modifier.height(8.dp))
        Tip("打卡达标 ${stats.days}/${stats.elapsed} 天 · 时长 ${hours(stats.hours)}h / 目标 ${hours(stats.target)}h")
    }
    val prevWeek = StudyPlan.addDays(week, -7)
    val prevRecord = remember(model.state, prevWeek) { model.state.obj("weeks").optJSONObject(prevWeek) }
    val prevHasGoals = remember(prevRecord) {
        (0..2).any { prevRecord?.arr("must")?.optString(it)?.isNotBlank() == true }
    }
    Section("必须完成（周目标 ×3）") {
        repeat(3) { index ->
            Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    Modifier.sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                        .toggleable(record.arr("md").optBoolean(index), enabled = enabled, role = Role.Checkbox,
                            onValueChange = { model.editWeek(week) { it.arr("md").put(index, !it.arr("md").optBoolean(index)) } })
                        .semantics { contentDescription = "完成目标 ${index + 1}" },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    RoundCheck(record.arr("md").optBoolean(index))
                }
                Box(Modifier.weight(1f)) {
                    AutoSaveField(model, DraftField.WeekGoal(week, index), "目标 ${index + 1}", record.arr("must").optString(index), enabled,
                        showLabel = false, placeholder = "目标 ${index + 1}，如：生理第 3-4 章网课+章节题")
                }
            }
            Divider()
        }
        Spacer(Modifier.height(4.dp))
        WebButton("复制上周目标", {
            if (!prevHasGoals) model.notify("上周没有目标") else confirmCopyGoals = true
        }, enabled = enabled)
    }
    Section("弹性任务", badge = "可选") {
        record.arr("ex").values().forEachIndexed { index, value ->
            val task = value as JSONObject
            val taskName = task.getString("n")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    TaskRow(taskName, task.getBoolean("d"), enabled) {
                        model.editWeek(week) { it.arr("ex").getJSONObject(index).put("d", !task.getBoolean("d")) }
                    }
                }
                WebButton("✕", { deleteFlexTarget = index to taskName }, enabled = enabled,
                    accessibilityLabel = "删除$taskName")
            }
        }
        AddField("加一条弹性任务…", enabled, draftKey = "flex-$week") { name ->
            model.editWeek(week) { w ->
                val ex = w.arr("ex")
                require(ex.values().none { (it as JSONObject).optString("n") == name }) { "任务已存在" }
                ex.put(JSONObject().put("n", name).put("d", false))
            }
        }
    }
    Section("周日复盘（30 分钟）") {
        AutoSaveField(model, DraftField.WeekReview(week), "本周回顾与下周调整", record.optString("review"), enabled, singleLine = false, showLabel = false,
            placeholder = "本周完成度如何？没完成的原因？下周怎么调整？")
    }
    WeekAutoReportSection(model, week, record, stats)
    if (confirmCopyGoals) {
        ConfirmDialog("复制上周目标？", "将用上周目标覆盖本周的 3 条目标，并重置完成状态。",
            { confirmCopyGoals = false }) { model.copyPreviousWeekGoals(week) }
    }
    deleteFlexTarget?.let { (index, name) ->
        ConfirmDialog("删除这条弹性任务？", "将从本周记录中删除「$name」。",
            { deleteFlexTarget = null }) {
            model.editWeek(week) { w ->
                val ex = w.arr("ex")
                if (index in 0 until ex.length() && ex.optJSONObject(index)?.optString("n") == name) {
                    ex.remove(index)
                }
            }
        }
    }
}

/** Isolated composable so typing in Sunday review only recomposes this card when blankness flips. */
@Composable
private fun WeekAutoReportSection(
    model: CheckinViewModel,
    week: String,
    record: JSONObject,
    stats: WeekStats,
) {
    Section("自动周报") {
        val context = LocalContext.current
        val completed = remember(record) { (0..2).count { record.arr("md").optBoolean(it) } }
        val hasReview by remember(model, week, record) {
            derivedStateOf { model.draftValue(DraftField.WeekReview(week), record.optString("review")).isNotBlank() }
        }
        val weekEnd = minOf(StudyPlan.addDays(week, 6), model.today)
        val isHistoricalWeek = weekEnd < model.today
        val report = remember(model.plan, model.state, model.today, week, stats, completed, hasReview) {
            val chapters = model.plan.subjects.mapNotNull { subject ->
                val count = if (!isHistoricalWeek) {
                    model.plan.chapterDone(subject, model.state)
                } else {
                    val key = subject.getString("k")
                    val totalChapters = subject.arr("ch").length()
                    val flags = model.state.obj("ch").arr(key)
                    val dates = model.state.obj("cd").optJSONObject(key)
                    val datedCount = (0 until totalChapters).count { idx ->
                        flags.optBoolean(idx) && dates?.optString(idx.toString())?.let { it.isNotEmpty() && it <= weekEnd } == true
                    }
                    val completedDate = model.state.obj("ce").optString(key)
                    if (datedCount == 0 && totalChapters > 0 && model.plan.chapterDone(subject, model.state) == totalChapters &&
                        completedDate.isNotEmpty() && completedDate <= weekEnd) {
                        totalChapters
                    } else {
                        datedCount
                    }
                }
                if (count == 0) null else "${subject.getString("name")} $count/${subject.arr("ch").length()}章"
            }
            val weekStreak = model.plan.streak(model.state, weekEnd)
            val goalStatus = if (stats.hours >= stats.target) "达标" else "欠 ${hours(stats.target - stats.hours)}h"
            val chapterPrefix = if (isHistoricalWeek) "截至 ${shortDate(weekEnd)} 章节" else "章节"
            val streakLabel = if (isHistoricalWeek) "当时连续打卡 $weekStreak 天" else "连续打卡 $weekStreak 天"
            "【考研周报 ${shortDate(week)}~${shortDate(StudyPlan.addDays(week, 6))}】\n" +
                "打卡 ${stats.days}/${stats.elapsed} 天｜时长 ${hours(stats.hours)}h（目标 ${hours(stats.target)}h，$goalStatus）\n" +
                "周目标完成 $completed/3｜周日复盘：${if (hasReview) "已填" else "未填"}\n" +
                "$chapterPrefix：${chapters.ifEmpty { listOf("暂无进度") }.joinToString("、")}\n$streakLabel。"
        }
        Text(report, Modifier.fillMaxWidth().background(webColors.bg, RoundedCornerShape(10.dp)).padding(11.dp),
            color = webColors.text, fontSize = 12.5.sp, lineHeight = 20.sp)
        Spacer(Modifier.height(8.dp))
        WebButton("复制周报文字", {
            model.flushDraft(DraftField.WeekReview(week))
            val copied = runCatching {
                val clipboard = context.getSystemService(ClipboardManager::class.java) ?: error("剪贴板不可用")
                clipboard.setPrimaryClip(ClipData.newPlainText("考研周报", report))
            }.isSuccess
            model.notify(if (copied) "周报已复制" else "复制失败")
        })
    }
}
