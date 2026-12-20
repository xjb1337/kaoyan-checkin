package com.xjb.kaoyancheckin

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class RolledToday(val today: String, val selected: String, val week: String)

internal fun rollToday(currentToday: String, selected: String, week: String, newToday: String): RolledToday =
    RolledToday(
        today = newToday,
        selected = CheckinCore.rollDate(selected, currentToday, newToday),
        week = CheckinCore.rollDate(week, StudyPlan.monday(currentToday), StudyPlan.monday(newToday)),
    )

/** Keep an explicitly edited historical date, but move a stale "today" write to the rolled day. */
internal fun resolveWriteDate(
    date: String?,
    previousToday: String,
    currentToday: String,
    selectedAfterRoll: String,
    selectedWasToday: Boolean,
): String = when {
    date == null -> selectedAfterRoll
    date == previousToday && selectedWasToday -> currentToday
    else -> date
}

class CheckinViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = CheckinRepository.get(application)
    // Writes already requested on pause must finish even if the Activity's ViewModel is cleared.
    private val writeJob = SupervisorJob()
    private val writeScope = CoroutineScope(writeJob + Dispatchers.Main.immediate)
    internal val hasPendingWrites: Boolean get() = writeJob.children.any { !it.isCompleted }
    private val drafts = DraftSaver(writeScope, save = { field, value ->
        val today = currentDay()
        commitChange { current -> patchDraft(current, field, value, today, System.currentTimeMillis()) }
    })
    private val messages = Channel<String>(Channel.BUFFERED)
    val events = messages.receiveAsFlow()
    private val undoPrefs = application.getSharedPreferences("undo_prefs", Context.MODE_PRIVATE)
    private val planLoaded: StudyPlan by lazy { StudyPlan.cached(application) }
    val plan: StudyPlan get() = planLoaded
    private var lastAppliedRevision: Long = -1L
    var state by mutableStateOf(CheckinCore.emptyState())
        private set
    var ready by mutableStateOf(false)
        private set
    internal var pendingUndo by mutableStateOf<UndoStep?>(null)
        private set
    private var dismissedUndo: String? = undoPrefs.getString("dismissed_token", null)
    private var skipNextResumeRefresh = true
    var loadError by mutableStateOf("")
        private set
    internal var recoveryRaw: String? = null
        private set
    var preview by mutableStateOf<JSONObject?>(null)
        private set
    private var pendingRaw: String? = null
    private var previewRequest = 0
    var today by mutableStateOf(CheckinCore.today())
        private set
    var selected by mutableStateOf(today)
    var week by mutableStateOf(StudyPlan.monday(today))
    private var currentPage by mutableIntStateOf(0)
    var page: Int
        get() = currentPage
        set(value) {
            if (value != currentPage) {
                flushDrafts()
                currentPage = value
            }
        }
    var exportSnapshot: String? = null

    init {
        // Subscribe before the initial read, so a simultaneous widget write cannot be missed.
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            repository.changes.collect {
                if (repository.revision != lastAppliedRevision) reload()
            }
        }
        viewModelScope.launch { reload() }
    }

    private suspend fun reload() {
        withContext(Dispatchers.IO) { plan }
        var rawOnFailure: String? = null
        try {
            val (parsed, rev) = try {
                repository.readParsed()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                rawOnFailure = runCatching { repository.read() }.getOrNull()
                throw e
            }
            state = parsed
            lastAppliedRevision = rev
            pendingUndo = liveUndo(state, System.currentTimeMillis())?.takeUnless { it.token == dismissedUndo }
            recoveryRaw = null
            loadError = ""
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            recoveryRaw = rawOnFailure ?: recoveryRaw
            val error = "原始存档无法读取或格式异常。已停止覆盖，请先导出原始存档，再从备份恢复。"
            if (loadError != error) notify(error)
            loadError = error
        }
        ready = true
    }

    fun notify(message: String) { messages.trySend(message) }

    fun resume(): Boolean {
        val current = CheckinCore.today()
        if (current == today) return false
        applyToday(current)
        return true
    }

    /** Single date source for every write; crossing midnight rolls the visible day first. */
    fun currentDay(): String {
        val current = CheckinCore.today()
        if (current != today) applyToday(current)
        return current
    }

    private fun applyToday(current: String) {
        val rolled = rollToday(today, selected, week, current)
        today = rolled.today
        selected = rolled.selected
        week = rolled.week
    }
    fun refresh() {
        if (skipNextResumeRefresh) {
            skipNextResumeRefresh = false
            return
        }
        viewModelScope.launch { reload() }
    }

    private fun change(success: String? = null, allowRecovery: Boolean = false, noChange: String? = null,
                       block: (JSONObject) -> JSONObject?) {
        writeScope.launch { commitChange(success, allowRecovery, noChange, block) }
    }

    private suspend fun commitChange(success: String? = null, allowRecovery: Boolean = false, noChange: String? = null,
                                     block: (JSONObject) -> JSONObject?): Boolean {
        return try {
            check(ready) { "正在读取本机数据" }
            check(loadError.isEmpty() || allowRecovery) { loadError }
            val updated = repository.updateState(allowRecovery, block)
            if (updated != null) {
                val (newState, rev) = updated
                if (allowRecovery) { recoveryRaw = null; loadError = ""; pendingRaw = null; preview = null }
                state = newState
                lastAppliedRevision = rev
                pendingUndo = liveUndo(newState, System.currentTimeMillis())?.takeUnless { it.token == dismissedUndo }
                runCatching { CheckinWidget.refreshAll(getApplication()) }
                success?.let(::notify)
            } else noChange?.let(::notify)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notify("未保存：${e.message}")
            false
        }
    }

    internal fun draftValue(field: DraftField, saved: String): String = drafts.value(field, saved)
    internal fun updateDraft(field: DraftField, value: String) = drafts.update(field, value)
    internal fun flushDraft(field: DraftField) = drafts.flush(field)
    internal fun clearDraft(field: DraftField) = drafts.clear(field)
    fun flushDrafts() = drafts.flushAll()

    fun edit(block: (JSONObject) -> Unit) {
        currentDay()
        change { it.apply(block) }
    }

    fun editDay(date: String? = null, block: (JSONObject) -> Unit) =
        editDayWithState(date) { _, _, day -> block(day) }

    private fun editDayWithState(date: String?, block: (JSONObject, String, JSONObject) -> Unit) {
        val previousToday = today
        val selectedWasToday = selected == previousToday
        val current = currentDay()
        val target = resolveWriteDate(date, previousToday, current, selected, selectedWasToday)
        val now = System.currentTimeMillis()
        change { state -> editDayRecord(state, target, current, now) { day -> block(state, target, day) } }
    }

    internal fun addCustomTask(date: String, name: String) =
        editDayWithState(date) { state, target, day ->
            require(name !in plan.recurringTasksOn(state, target)) { "当天已有同名固定任务" }
            val tasks = day.arr("c")
            require(tasks.values().none { (it as JSONObject).optString("n") == name }) { "任务已存在" }
            day.put("c", tasks.put(JSONObject().put("n", name).put("d", false)))
        }

    fun toggleTask(date: String, id: String) {
        val previousToday = today
        val selectedWasToday = selected == previousToday
        val current = currentDay()
        val target = resolveWriteDate(date, previousToday, current, selected, selectedWasToday)
        val now = System.currentTimeMillis()
        change { toggleTaskWithUndo(it, plan, target, current, id, now) }
    }

    internal fun dismissUndo(token: String) {
        dismissedUndo = token
        undoPrefs.edit().putString("dismissed_token", token).apply()
        if (pendingUndo?.token == token) pendingUndo = null
    }
    internal fun undoTask(step: UndoStep) {
        val current = currentDay()
        val now = System.currentTimeMillis()
        change(noChange = "撤销已过期或任务已变化") {
            undoTask(it, plan, step.token, current, now)
        }
    }

    fun editWeek(date: String? = null, block: (JSONObject) -> Unit) {
        val previousWeek = week
        val previousToday = today
        val wasCurrentWeek = previousWeek == StudyPlan.monday(previousToday)
        val current = currentDay()
        val target = if (date != null && date == previousWeek && wasCurrentWeek) week else date ?: week
        val now = System.currentTimeMillis()
        change {
            require(target <= StudyPlan.monday(current)) { "未来周目标只读" }
            val record = it.obj("weeks").optJSONObject(target) ?: StudyPlan.week()
            block(record)
            record.put("u", now)
            it.obj("weeks").put(target, record)
            it
        }
    }

    fun copyPreviousWeekGoals(week: String? = null) {
        val previousWeek = this.week
        val previousToday = today
        val wasCurrentWeek = previousWeek == StudyPlan.monday(previousToday)
        val current = currentDay()
        val target = if (week != null && week == previousWeek && wasCurrentWeek) this.week else week ?: this.week
        // Main.immediate queues these writes on the mutex before the copy operation.
        (0..2).forEach { flushDraft(DraftField.WeekGoal(target, it)) }
        change(success = "已复制上周目标", noChange = "上周没有目标") {
            require(target <= StudyPlan.monday(current)) { "未来周目标只读" }
            val previous = it.obj("weeks").optJSONObject(StudyPlan.addDays(target, -7))
            val hasPrevGoals = (0..2).any { idx -> previous?.arr("must")?.optString(idx)?.isNotBlank() == true }
            if (hasPrevGoals && plan.copyPreviousWeekGoals(it, target)) it else null
        }
    }

    fun deleteCustomTask(date: String = selected, id: String) {
        val previousToday = today
        val selectedWasToday = selected == previousToday
        val current = currentDay()
        val target = resolveWriteDate(date, previousToday, current, selected, selectedWasToday)
        val now = System.currentTimeMillis()
        change { state ->
            editDayRecord(state, target, current, now) { plan.deleteCustomTask(it, id) }
            val undo = state.optJSONObject("_undo")
            if (undo != null && undo.optString("task") == id && undo.optString("date") == target) {
                state.remove("_undo")
            }
            state
        }
    }

    fun adjustWords(date: String, field: String, delta: Int) {
        val previousToday = today
        val selectedWasToday = selected == previousToday
        val current = currentDay()
        val target = resolveWriteDate(date, previousToday, current, selected, selectedWasToday)
        val flushed = flushDraft(DraftField.Words(date, field))
        if (target != date && flushed != null) {
            notify("日期已切换，请确认后再操作")
            return
        }
        editDay(target) { day ->
            val w = day.obj("w")
            w.put(field, (w.optInt(field, 0) + delta).coerceIn(0, 2000))
            day.put("w", w)
        }
    }

    fun setHours(date: String, subject: String, hours: Double) = editDay(date) { record ->
        val updated = CheckinCore.setHours(record, subject, hours)
        record.put("h", updated.get("h")).put("sh", updated.get("sh"))
    }

    fun adjustHours(date: String, subject: String, delta: Double) {
        val previousToday = today
        val selectedWasToday = selected == previousToday
        val current = currentDay()
        val target = resolveWriteDate(date, previousToday, current, selected, selectedWasToday)
        val flushed = flushDraft(DraftField.Hours(date, subject))
        if (target != date && flushed != null) {
            notify("日期已切换，请确认后再操作")
            return
        }
        editDay(target) { day ->
            val value = (day.obj("sh").optDouble(subject, 0.0) + delta).coerceAtLeast(0.0)
            val updated = CheckinCore.setHours(day, subject, value)
            day.put("h", updated.get("h")).put("sh", updated.get("sh"))
        }
    }

    /** Commit focus timer duration to its explicit startDate (never rolled forward across midnight). */
    fun recordTimerHours(date: String, subject: String, addedHours: Double, minutes: Int): Boolean {
        if (addedHours <= 0.0 || !ready || loadError.isNotEmpty()) return false
        val current = currentDay()
        val target = if (CheckinCore.validDate(date) && date <= current) date else current
        val existingTotal = state.obj("days").optJSONObject(target)?.optDouble("h", 0.0) ?: 0.0
        if (existingTotal + addedHours > 24.0001) {
            notify("一天的学习时长不能超过 24 小时")
            return false
        }
        flushDraft(DraftField.Hours(target, subject))
        val now = System.currentTimeMillis()
        change(success = "已计入 $subject ${minutes} 分钟（+${hours(addedHours)}h）") { state ->
            editDayRecord(state, target, current, now) { day ->
                val value = (day.obj("sh").optDouble(subject, 0.0) + addedHours).coerceAtLeast(0.0)
                val updated = CheckinCore.setHours(day, subject, value)
                day.put("h", updated.get("h")).put("sh", updated.get("sh"))
            }
        }
        return true
    }

    /** Async commit that verifies 24h cap on fresh post-flush state and only resolves true after DB persistence succeeds. */
    fun recordTimerHoursAsync(
        date: String,
        subject: String,
        addedHours: Double,
        minutes: Int,
        onResult: (Boolean) -> Unit,
    ) {
        if (addedHours <= 0.0 || !ready || loadError.isNotEmpty()) {
            if (loadError.isNotEmpty()) notify("存档异常，无法写入")
            onResult(false)
            return
        }
        val current = currentDay()
        val target = if (CheckinCore.validDate(date) && date <= current) date else current
        flushDraft(DraftField.Hours(target, subject))
        val now = System.currentTimeMillis()
        viewModelScope.launch {
            var capExceeded = false
            val ok = commitChange { fresh ->
                val existingTotal = fresh.obj("days").optJSONObject(target)?.optDouble("h", 0.0) ?: 0.0
                if (existingTotal + addedHours > 24.0001) {
                    capExceeded = true
                    return@commitChange null
                }
                editDayRecord(fresh, target, current, now) { day ->
                    val value = (day.obj("sh").optDouble(subject, 0.0) + addedHours).coerceAtLeast(0.0)
                    val updated = CheckinCore.setHours(day, subject, value)
                    day.put("h", updated.get("h")).put("sh", updated.get("sh"))
                }
            }
            if (capExceeded) {
                notify("一天的学习时长不能超过 24 小时")
                onResult(false)
            } else if (ok) {
                notify("已计入 $subject ${minutes} 分钟（+${hours(addedHours)}h）")
                onResult(true)
            } else {
                onResult(false)
            }
        }
    }

    fun stage(raw: String) {
        val request = ++previewRequest
        pendingRaw = null
        preview = null
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.Default) { CheckinCore.parseBackup(raw) } }
                .onSuccess { if (request == previewRequest) { pendingRaw = raw; preview = it; notify("备份检查通过，请选择合并或完整恢复") } }
                .onFailure { if (request == previewRequest) notify("无法读取：${it.message}") }
        }
    }

    fun import(mode: String) {
        val raw = pendingRaw ?: return
        drafts.clearAll()
        change("恢复成功，原记录已留本机副本", true) { CheckinCore.importBackup(it, raw, mode, recoveryRaw = recoveryRaw) }
    }

    fun restorePrevious() {
        val damagedDocument = recoveryRaw
        drafts.clearAll()
        change("已恢复上次导入前的记录", allowRecovery = true, noChange = "还没有导入前副本") { current ->
            val raw = current.optString("_recovery", "").ifEmpty {
                runCatching { JSONObject(damagedDocument ?: "{}").optString("_recovery", "") }.getOrDefault("")
            }
            if (raw.isEmpty()) null
            else CheckinCore.importBackup(current, raw, "replace", recoveryRaw = damagedDocument)
        }
    }

    fun exportText(): String = recoveryRaw ?: CheckinCore.backupJSON(state)
    fun confirmBackup() = edit { it.put("bk", System.currentTimeMillis()) }

    fun makeup(date: String) {
        val current = currentDay()
        change { plan.useMakeup(date, it, current); it }
    }

    fun toggleChapter(subject: JSONObject, index: Int) {
        val current = currentDay()
        change { state -> toggleChapter(state, subject, index, current) }
    }

    fun setChapterFirstDate(subject: JSONObject, date: String) {
        val current = currentDay()
        if (date <= current) {
            change { state -> setChapterFirstDate(state, subject.getString("k"), date) }
        }
    }

    internal fun selectStudyFocus(key: String?) {
        val current = currentDay()
        change(if (key == null) "已切回原计划" else "已切换主攻科目") {
            it.apply { plan.selectFocus(this, key, current) }
        }
    }

    fun retireTask(name: String) = edit { current ->
        StudyPlan.retireRecurringTask(current, name)
    }

    internal fun addRecurringTask(name: String) {
        val date = currentDay()
        change { it.apply { StudyPlan.addRecurringTask(this, name, date) } }
    }

    internal suspend fun applyAiActions(actions: List<AiProposedAction>): List<AiActionOutcome> {
        if (actions.isEmpty()) return emptyList()
        if (loadError.isNotEmpty()) {
            return actions.map { AiActionOutcome(it.id, false, "存档异常，无法写入") }
        }
        flushDrafts()
        val current = currentDay()
        val now = System.currentTimeMillis()
        var outcomes: List<AiActionOutcome> = emptyList()
        val ok = commitChange { original ->
            val result = AiActionExecutor.applyBatch(original, plan, current, actions, now)
            outcomes = result.outcomes
            result.state
        }
        if (!ok) {
            outcomes = if (outcomes.isEmpty()) {
                actions.map { AiActionOutcome(it.id, false, "写入失败") }
            } else {
                outcomes.map { if (it.success) it.copy(success = false, message = "保存校验失败，未写入") else it }
            }
        }
        return outcomes
    }

    fun wipe() {
        drafts.clearAll()
        change("已清空打卡数据，保留设置与固定任务") {
            CheckinCore.emptyState().put("settings", it.get("settings")).put("recur", it.get("recur"))
                .put("recurFrom", it.optJSONObject("recurFrom")).put("tip", 1)
        }
    }

    override fun onCleared() {
        flushDrafts()
        writeJob.complete()
        super.onCleared()
    }
}
