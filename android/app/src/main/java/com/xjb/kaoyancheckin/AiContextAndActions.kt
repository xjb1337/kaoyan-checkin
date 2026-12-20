package com.xjb.kaoyancheckin

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

internal data class AiParsedReply(
    val reply: String,
    val actions: List<AiProposedAction>,
)

internal data class AiActionOutcome(
    val id: String,
    val success: Boolean,
    val message: String,
)

internal data class AiBatchResult(
    val state: JSONObject?,
    val outcomes: List<AiActionOutcome>,
)

internal object AiContextBuilder {
    private const val RECENT_DAYS_COUNT = 14

    fun buildSnapshot(plan: StudyPlan, state: JSONObject, today: String): JSONObject {
        val currentPhase = plan.phase(today, state)
        val todayTasks = plan.tasks(today, state, today).map { task ->
            JSONObject()
                .put("id", task.id)
                .put("label", task.label)
                .put("tag", task.tag)
                .put("done", plan.isDone(state.obj("days").optJSONObject(today), task.id))
        }
        val recentDays = JSONArray()
        val daysObj = state.obj("days")
        val allDates = (0 until RECENT_DAYS_COUNT).map { offset ->
            StudyPlan.addDays(today, -offset.toLong())
        }.filter { it >= plan.historyStart }
        allDates.forEach { date ->
            val record = daysObj.optJSONObject(date)
            if (record != null || date == today) {
                val entry = JSONObject()
                    .put("date", date)
                    .put("minDone", plan.minCount(date, state))
                    .put("minReq", plan.minRequired(date, state))
                    .put("satisfied", plan.satisfied(date, state))
                    .put("makeup", plan.isMakeup(date, state))
                    .put("hours", record?.optDouble("h", 0.0) ?: 0.0)
                record?.optJSONObject("sh")?.takeIf { it.length() > 0 }?.let { entry.put("subjectHours", it) }
                record?.optJSONObject("w")?.let { entry.put("words", it) }
                record?.optJSONObject("rw")?.let { rw ->
                    val compact = JSONObject()
                    if (rw.optString("g").isNotBlank()) compact.put("g", rw.optString("g").take(200))
                    if (rw.optString("s").isNotBlank()) compact.put("s", rw.optString("s").take(200))
                    if (rw.optString("n").isNotBlank()) compact.put("n", rw.optString("n").take(200))
                    if (compact.length() > 0) entry.put("review", compact)
                }
                if (record != null) {
                    val checkedIds = JSONArray()
                    record.obj("t").namesList().filter { record.obj("t").optBoolean(it) }.forEach { checkedIds.put(it) }
                    entry.put("doneTaskIds", checkedIds)
                    val customArr = record.arr("c")
                    if (customArr.length() > 0) {
                        val compactCustom = JSONArray()
                        customArr.values().filterIsInstance<JSONObject>().forEach { item ->
                            compactCustom.put(JSONObject().put("n", item.optString("n")).put("d", item.optBoolean("d")))
                        }
                        entry.put("customTasks", compactCustom)
                    }
                    val skippedArr = record.arr("sk")
                    if (skippedArr.length() > 0) entry.put("skippedRecurring", skippedArr)
                }
                recentDays.put(entry)
            }
        }

        val currentMonday = StudyPlan.monday(today)
        val previousMonday = StudyPlan.addDays(currentMonday, -7)
        val weeksObj = state.obj("weeks")
        val weeksJson = JSONObject()
        listOf(currentMonday, previousMonday).forEach { mon ->
            weeksObj.optJSONObject(mon)?.let { weeksJson.put(mon, it) }
        }

        val subjectsJson = JSONArray()
        plan.subjects.forEach { base ->
            val windowed = plan.subjectWindow(base, state)
            val key = base.getString("k")
            val flags = state.obj("ch").arr(key)
            val chapters = JSONArray()
            val names = base.arr("ch")
            for (i in 0 until names.length()) {
                chapters.put(JSONObject().put("i", i).put("n", names.optString(i)).put("d", flags.optBoolean(i)))
            }
            val item = JSONObject()
                .put("k", key)
                .put("name", base.getString("name"))
                .put("start", windowed.getString("s"))
                .put("end", windowed.getString("e"))
                .put("done", plan.chapterDone(base, state))
                .put("total", names.length())
                .put("chapters", chapters)
            state.obj("cf").optString(key).takeIf { it.isNotEmpty() }?.let { item.put("firstDate", it) }
            state.obj("ce").optString(key).takeIf { it.isNotEmpty() }?.let { item.put("completedDate", it) }
            subjectsJson.put(item)
        }

        val settings = state.obj("settings")
        val wp = wordProgress(state, today)
        val focusKey = plan.focusSubject(today, state)?.optString("k")
        val weekday = LocalDate.parse(today).dayOfWeek.value

        return JSONObject()
            .put("today", today)
            .put("weekday", weekday)
            .put("planStart", plan.start)
            .put("historyStart", plan.historyStart)
            .put("streak", plan.streak(state, today))
            .put("makeupLeftThisMonth", plan.makeupLeft(today.take(7), state))
            .put("phase", JSONObject()
                .put("name", currentPhase.optString("name"))
                .put("goalHours", currentPhase.optDouble("gh", 1.5))
                .put("minRequired", plan.minRequired(today, state))
                .put("start", currentPhase.optString("s"))
                .put("end", currentPhase.optString("e")))
            .put("focusSubjectKey", focusKey ?: JSONObject.NULL)
            .put("todayTasks", JSONArray(todayTasks))
            .put("recentDays", recentDays)
            .put("currentWeekMonday", currentMonday)
            .put("weeks", weeksJson)
            .put("subjects", subjectsJson)
            .put("recurringTasks", state.arr("recur"))
            .put("scores", state.arr("scores"))
            .put("wordsSummary", JSONObject()
                .put("total", wp.total)
                .put("goal", wp.goal)
                .put("base", settings.optInt("wordBase", CheckinCore.DEFAULT_WORD_BASE))
                .put("remaining", wp.remaining))
            .put("settings", JSONObject()
                .put("exam", plan.exam(state))
                .put("wordBase", settings.optInt("wordBase", CheckinCore.DEFAULT_WORD_BASE))
                .put("wordGoal", settings.optInt("wordGoal", CheckinCore.DEFAULT_WORD_GOAL)))
    }

    fun buildSystemPrompt(plan: StudyPlan, state: JSONObject, today: String): String {
        val snapshot = buildSnapshot(plan, state, today)
        return """你是考研打卡 App 的内置学习助手。
你的职责：
1. 根据用户的自然语言，帮助回答学习进度/统计问题。
2. 当用户表达「记录做了什么」或「调整计划」时，生成对应的结构化操作列表 `actions`，供用户预览确认后执行。

输出格式要求（严格遵守）：
你必须只输出一个合法的 JSON 对象，不要包含任何 Markdown 代码块之外的多余文字：
{"reply":"简洁的中文回复（直接给结论或确认提示，不啰嗦）","actions":[...]}

如果只是问答、无需修改数据，`actions` 设为 `[]`。
当 `actions` 非空时，这些操作尚未执行，需要用户点击确认；`reply` 必须用「已生成预览，请确认后执行」等确认语气，不要写成「已记录/已修改/已设为」。
如果用户表述存在歧义（例如科目、日期、具体数值不明确），先在 `reply` 里简短追问，不要胡乱猜写 `actions`。
禁止编造数据；绝对不能对未来日期（>$today）写入每日打卡/时长/单词/复盘/补签/模考记录。

可用 action 的 `type` 与字段：
1. `set_task_done`: `{"type":"set_task_done","date":"YYYY-MM-DD","taskId":"任务ID(如 words/drill/phy/r:固定任务名/c:自定义任务名)","done":true}`
2. `add_custom_task`: `{"type":"add_custom_task","date":"YYYY-MM-DD","name":"任务名","done":false}`
3. `delete_custom_task`: `{"type":"delete_custom_task","date":"YYYY-MM-DD","taskId":"c:任务名 或 r:固定任务名"}`
4. `set_hours`: `{"type":"set_hours","date":"YYYY-MM-DD","subject":"西综|英语|政治|其他|自定义科目","hours":2.5}` (0..24)
5. `adjust_hours`: `{"type":"adjust_hours","date":"YYYY-MM-DD","subject":"西综|英语|政治|其他|自定义科目","delta":1.0}`
6. `set_words`: `{"type":"set_words","date":"YYYY-MM-DD","newWords":50,"reviewWords":120}` (两个字段至少一个，0..2000 整数)
7. `adjust_words`: `{"type":"adjust_words","date":"YYYY-MM-DD","newDelta":40,"reviewDelta":80}` (两个字段至少一个)
8. `update_daily_review`: `{"type":"update_daily_review","date":"YYYY-MM-DD","doneText":"做了什么/收获","stuckText":"卡点","nextText":"明天第一步"}` (只传要改的字段；追加模式请结合快照中现有内容合并)
9. `set_chapter_done`: `{"type":"set_chapter_done","subjectKey":"phys|bioc|path|med|surg|hum","index":0,"done":true,"date":"YYYY-MM-DD"}` (`index` 为 0-based)
10. `set_chapter_first_date`: `{"type":"set_chapter_first_date","subjectKey":"phys|bioc|path|med|surg|hum","date":"YYYY-MM-DD"}`
11. `complete_first_round`: `{"type":"complete_first_round","subjectKey":"phys|bioc|path|med|surg|hum","date":"YYYY-MM-DD"}`
12. `use_makeup`: `{"type":"use_makeup","date":"YYYY-MM-DD"}`
13. `add_mock_score`: `{"type":"add_mock_score","date":"YYYY-MM-DD","name":"卷子名","total":210,"parts":{"phys":50,"bioc":30,"path":30,"med":50,"surg":35,"hum":15}}` (`total` 0..300，`parts` 可选且合计<=total)
14. `update_week_goal`: `{"type":"update_week_goal","week":"周一YYYY-MM-DD","index":0,"text":"目标内容","done":false}` (`index` 为 0..2，`text`/`done` 至少传一个)
15. `add_week_extra_task`: `{"type":"add_week_extra_task","week":"周一YYYY-MM-DD","name":"加练任务","done":false}`
16. `update_week_review`: `{"type":"update_week_review","week":"周一YYYY-MM-DD","text":"本周复盘"}`
17. `select_study_focus`: `{"type":"select_study_focus","subjectKey":"phys|bioc|path|med|surg|hum 或 null 表示切回原计划"}`
18. `set_subject_window`: `{"type":"set_subject_window","subjectKey":"phys|bioc|path|med|surg|hum","start":"YYYY-MM-DD","end":"YYYY-MM-DD"}`
19. `set_exam_date`: `{"type":"set_exam_date","date":"YYYY-MM-DD"}` (范围 ${plan.start}..2028-08-31)
20. `set_word_settings`: `{"type":"set_word_settings","wordBase":1300,"wordGoal":5500}` (至少传一个)
21. `add_recurring_task`: `{"type":"add_recurring_task","name":"固定任务名","fromDate":"YYYY-MM-DD"}`
22. `retire_recurring_task`: `{"type":"retire_recurring_task","name":"固定任务名"}`

注意：
- 用户说「今天背了40个新词」时，若快照里今天已有新词数，请判断他是「追加」(`adjust_words`) 还是「总数设置为」(`set_words`)。
- 用户说「学了2小时西综」同理：通常用 `adjust_hours` 累加，若说「今天西综一共2小时」则用 `set_hours`。
- 科目中文名对应：`生理`→`phys`、`生化`→`bioc`、`病理`→`path`、`内科`→`med`、`外科`→`surg`、`人文`→`hum`。
- 若用户提到的任务名匹配 `todayTasks` 里的 `label`，使用对应 `id`（例如 `r:...`、`c:...`、`words`、`drill`、`phy`）。

当前用户学习数据快照（JSON）：
$snapshot"""
    }
}

internal object AiResponseParser {
    private val thinkRegex = Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE)
    private val fenceRegex = Regex("```(?:json)?\\s*([\\s\\S]*?)```", RegexOption.IGNORE_CASE)

    fun parse(rawText: String, plan: StudyPlan, state: JSONObject, today: String): AiParsedReply {
        val cleaned = rawText.replace(thinkRegex, "").trim()
        val jsonCandidate = extractJsonObject(cleaned)
        if (jsonCandidate == null) {
            return AiParsedReply(reply = cleaned.ifEmpty { "（无回复内容）" }, actions = emptyList())
        }
        val obj = runCatching { JSONObject(jsonCandidate) }.getOrNull()
            ?: return AiParsedReply(reply = cleaned.ifEmpty { "（无法解析回复）" }, actions = emptyList())
        val reply = obj.optString("reply", "").ifBlank {
            if (obj.optJSONArray("actions")?.length() ?: 0 > 0) "已生成以下操作预览，请确认执行。" else cleaned
        }
        val arr = obj.optJSONArray("actions") ?: JSONArray()
        val actions = (0 until arr.length()).mapNotNull { idx ->
            val rawAction = arr.optJSONObject(idx) ?: return@mapNotNull null
            buildProposal(rawAction, plan, state, today)
        }
        return AiParsedReply(reply = reply, actions = actions)
    }

    internal fun extractJsonObject(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) return trimmed
        fenceRegex.find(trimmed)?.groupValues?.getOrNull(1)?.trim()?.let { fenced ->
            if (fenced.startsWith("{") && fenced.endsWith("}")) return fenced
        }
        val start = trimmed.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until trimmed.length) {
            val ch = trimmed[i]
            if (escaped) { escaped = false; continue }
            if (ch == '\\' && inString) { escaped = true; continue }
            if (ch == '"') { inString = !inString; continue }
            if (!inString) {
                if (ch == '{') depth++
                else if (ch == '}') {
                    depth--
                    if (depth == 0) return trimmed.substring(start, i + 1)
                }
            }
        }
        return null
    }

    private fun buildProposal(raw: JSONObject, plan: StudyPlan, state: JSONObject, today: String): AiProposedAction? {
        val type = raw.optString("type").trim()
        if (type.isEmpty()) return null
        val params = raw.copyJson()
        val days = state.obj("days")
        val subjectsByKey = plan.subjects.associateBy { it.getString("k") }

        fun subjectName(key: String): String = subjectsByKey[key]?.optString("name") ?: key
        fun chapterName(key: String, idx: Int): String =
            subjectsByKey[key]?.arr("ch")?.optString(idx)?.takeIf { it.isNotBlank() } ?: "第 ${idx + 1} 章"
        fun taskLabel(date: String, id: String): String =
            plan.tasks(date, state, today).firstOrNull { it.id == id }?.label ?: id.removePrefix("r:").removePrefix("c:")

        return when (type) {
            "set_task_done" -> {
                val date = raw.optString("date").ifBlank { today }
                val taskId = raw.optString("taskId").trim()
                val done = raw.optBoolean("done", true)
                if (taskId.isEmpty()) return null
                val before = if (plan.isDone(days.optJSONObject(date), taskId)) "已完成" else "未完成"
                val after = if (done) "已完成" else "未完成"
                AiProposedAction(
                    type = type,
                    params = params.put("date", date).put("taskId", taskId).put("done", done),
                    summary = "${if (done) "勾选" else "取消勾选"}「${taskLabel(date, taskId)}」",
                    detail = "$before → $after",
                    targetDate = date,
                )
            }
            "add_custom_task" -> {
                val date = raw.optString("date").ifBlank { today }
                val name = raw.optString("name").trim()
                val done = raw.optBoolean("done", false)
                if (name.isEmpty()) return null
                AiProposedAction(
                    type = type,
                    params = params.put("date", date).put("name", name).put("done", done),
                    summary = "新增当日任务「$name」",
                    detail = if (done) "初始状态：已完成" else "初始状态：未完成",
                    targetDate = date,
                )
            }
            "delete_custom_task" -> {
                val date = raw.optString("date").ifBlank { today }
                val taskId = raw.optString("taskId").trim()
                if (!taskId.startsWith("c:") && !taskId.startsWith("r:")) return null
                val isRecurring = taskId.startsWith("r:")
                AiProposedAction(
                    type = type,
                    params = params.put("date", date).put("taskId", taskId),
                    summary = if (isRecurring) "当日跳过固定任务「${taskId.substring(2)}」" else "删除自定义任务「${taskId.substring(2)}」",
                    detail = if (isRecurring) "仅跳过 $date 当天" else "不可撤销，仅删当日该任务",
                    targetDate = date,
                    destructive = true,
                    selected = false,
                )
            }
            "set_hours" -> {
                val date = raw.optString("date").ifBlank { today }
                val subject = raw.optString("subject").trim()
                val targetHours = raw.optDouble("hours", Double.NaN)
                if (subject.isEmpty() || !targetHours.isFinite()) return null
                val before = days.obj(date).obj("sh").optDouble(subject, 0.0)
                AiProposedAction(
                    type = type,
                    params = params.put("date", date).put("subject", subject).put("hours", targetHours),
                    summary = "设置「$subject」时长",
                    detail = "${hours(before)}h → ${hours(targetHours)}h",
                    targetDate = date,
                )
            }
            "adjust_hours" -> {
                val date = raw.optString("date").ifBlank { today }
                val subject = raw.optString("subject").trim()
                val delta = raw.optDouble("delta", Double.NaN)
                if (subject.isEmpty() || !delta.isFinite()) return null
                val before = days.obj(date).obj("sh").optDouble(subject, 0.0)
                val after = (before + delta).coerceIn(0.0, 24.0)
                val sign = if (delta >= 0) "+" else ""
                AiProposedAction(
                    type = type,
                    params = params.put("date", date).put("subject", subject).put("delta", delta),
                    summary = "调整「$subject」时长（${sign}${hours(delta)}h）",
                    detail = "${hours(before)}h → ${hours(after)}h",
                    targetDate = date,
                )
            }
            "set_words" -> {
                val date = raw.optString("date").ifBlank { today }
                val hasNew = raw.has("newWords") && !raw.isNull("newWords")
                val hasReview = raw.has("reviewWords") && !raw.isNull("reviewWords")
                if (!hasNew && !hasReview) return null
                val w = days.obj(date).obj("w")
                val parts = mutableListOf<String>()
                if (hasNew) parts.add("新词 ${w.optInt("n", 0)} → ${raw.optInt("newWords")}")
                if (hasReview) parts.add("复习 ${w.optInt("r", 0)} → ${raw.optInt("reviewWords")}")
                AiProposedAction(
                    type = type,
                    params = params.put("date", date),
                    summary = "设置背单词数",
                    detail = parts.joinToString(" · "),
                    targetDate = date,
                )
            }
            "adjust_words" -> {
                val date = raw.optString("date").ifBlank { today }
                val hasNew = raw.has("newDelta") && !raw.isNull("newDelta")
                val hasReview = raw.has("reviewDelta") && !raw.isNull("reviewDelta")
                if (!hasNew && !hasReview) return null
                val w = days.obj(date).obj("w")
                val parts = mutableListOf<String>()
                if (hasNew) {
                    val d = raw.optInt("newDelta")
                    val before = w.optInt("n", 0)
                    parts.add("新词 $before → ${(before + d).coerceIn(0, 2000)} (${if (d >= 0) "+" else ""}$d)")
                }
                if (hasReview) {
                    val d = raw.optInt("reviewDelta")
                    val before = w.optInt("r", 0)
                    parts.add("复习 $before → ${(before + d).coerceIn(0, 2000)} (${if (d >= 0) "+" else ""}$d)")
                }
                AiProposedAction(
                    type = type,
                    params = params.put("date", date),
                    summary = "增减背单词数",
                    detail = parts.joinToString(" · "),
                    targetDate = date,
                )
            }
            "update_daily_review" -> {
                val date = raw.optString("date").ifBlank { today }
                val parts = mutableListOf<String>()
                if (raw.has("doneText") && !raw.isNull("doneText")) parts.add("收获：${raw.optString("doneText").take(60)}")
                if (raw.has("stuckText") && !raw.isNull("stuckText")) parts.add("卡点：${raw.optString("stuckText").take(60)}")
                if (raw.has("nextText") && !raw.isNull("nextText")) parts.add("明日：${raw.optString("nextText").take(60)}")
                if (parts.isEmpty()) return null
                AiProposedAction(
                    type = type,
                    params = params.put("date", date),
                    summary = "更新每日复盘",
                    detail = parts.joinToString("\n"),
                    targetDate = date,
                )
            }
            "set_chapter_done" -> {
                val key = raw.optString("subjectKey").trim()
                val idx = raw.optInt("index", -1)
                val done = raw.optBoolean("done", true)
                val date = raw.optString("date").ifBlank { today }
                val subject = subjectsByKey[key] ?: return null
                if (idx !in 0 until subject.arr("ch").length()) return null
                val before = state.obj("ch").arr(key).optBoolean(idx)
                AiProposedAction(
                    type = type,
                    params = params.put("subjectKey", key).put("index", idx).put("done", done).put("date", date),
                    summary = "${if (done) "标记完成" else "取消完成"} ${subjectName(key)}「${chapterName(key, idx)}」",
                    detail = "${if (before) "已完成" else "未完成"} → ${if (done) "已完成" else "未完成"}",
                    targetDate = date,
                )
            }
            "set_chapter_first_date" -> {
                val key = raw.optString("subjectKey").trim()
                val date = raw.optString("date").trim()
                if (key !in subjectsByKey || !CheckinCore.validDate(date)) return null
                val before = state.obj("cf").optString(key).ifEmpty { "未记录" }
                AiProposedAction(
                    type = type,
                    params = params.put("subjectKey", key).put("date", date),
                    summary = "补录 ${subjectName(key)} 首轮开始日期",
                    detail = "$before → $date",
                    targetDate = date,
                )
            }
            "complete_first_round" -> {
                val key = raw.optString("subjectKey").trim()
                val date = raw.optString("date").ifBlank { today }
                if (key !in subjectsByKey) return null
                val total = subjectsByKey[key]!!.arr("ch").length()
                val before = plan.chapterDone(subjectsByKey[key]!!, state)
                AiProposedAction(
                    type = type,
                    params = params.put("subjectKey", key).put("date", date),
                    summary = "标记 ${subjectName(key)} 第一轮全部完成",
                    detail = "$before/$total 章 → $total/$total 章",
                    targetDate = date,
                )
            }
            "use_makeup" -> {
                val date = raw.optString("date").trim()
                if (!CheckinCore.validDate(date)) return null
                val left = plan.makeupLeft(date.take(7), state)
                AiProposedAction(
                    type = type,
                    params = params.put("date", date),
                    summary = "使用补签卡补签",
                    detail = "该月剩余补签卡：$left 张",
                    targetDate = date,
                )
            }
            "add_mock_score" -> {
                val date = raw.optString("date").ifBlank { today }
                val name = raw.optString("name").trim().ifEmpty { "模考" }
                val total = raw.optDouble("total", Double.NaN)
                if (!total.isFinite()) return null
                val partsObj = raw.optJSONObject("parts") ?: JSONObject()
                val partsDesc = ScoreEntry.describe(partsObj)
                AiProposedAction(
                    type = type,
                    params = params.put("date", date).put("name", name).put("total", total).put("parts", partsObj),
                    summary = "记录模考「$name」$total 分",
                    detail = partsDesc.ifEmpty { "未分科登记" },
                    targetDate = date,
                )
            }
            "update_week_goal" -> {
                val rawWeek = raw.optString("week").ifBlank { StudyPlan.monday(today) }
                if (!CheckinCore.validDate(rawWeek)) return null
                val week = StudyPlan.monday(rawWeek)
                val idx = raw.optInt("index", -1)
                if (idx !in 0..2) return null
                val hasText = raw.has("text") && !raw.isNull("text")
                val hasDone = raw.has("done") && !raw.isNull("done")
                if (!hasText && !hasDone) return null
                val record = state.obj("weeks").optJSONObject(week)
                val oldText = record?.arr("must")?.optString(idx).orEmpty()
                val newText = if (hasText) raw.optString("text") else oldText
                val statusPart = if (hasDone) "（${if (raw.optBoolean("done")) "已完成" else "未完成"}）" else ""
                AiProposedAction(
                    type = type,
                    params = params.put("week", week).put("index", idx),
                    summary = "更新本周目标 #${idx + 1}$statusPart",
                    detail = if (hasText) "${oldText.ifEmpty { "（空）" }} → ${newText.ifEmpty { "（空）" }}" else newText.ifEmpty { "（空）" },
                    targetDate = week,
                )
            }
            "add_week_extra_task" -> {
                val rawWeek = raw.optString("week").ifBlank { StudyPlan.monday(today) }
                if (!CheckinCore.validDate(rawWeek)) return null
                val week = StudyPlan.monday(rawWeek)
                val name = raw.optString("name").trim()
                if (name.isEmpty()) return null
                AiProposedAction(
                    type = type,
                    params = params.put("week", week).put("name", name),
                    summary = "新增周加练任务「$name」",
                    detail = if (raw.optBoolean("done", false)) "初始状态：已完成" else "初始状态：未完成",
                    targetDate = week,
                )
            }
            "update_week_review" -> {
                val rawWeek = raw.optString("week").ifBlank { StudyPlan.monday(today) }
                if (!CheckinCore.validDate(rawWeek)) return null
                val week = StudyPlan.monday(rawWeek)
                val text = raw.optString("text")
                AiProposedAction(
                    type = type,
                    params = params.put("week", week).put("text", text),
                    summary = "更新周复盘",
                    detail = text.take(80),
                    targetDate = week,
                )
            }
            "select_study_focus" -> {
                val key = if (raw.isNull("subjectKey")) null else raw.optString("subjectKey").trim().takeIf { it.isNotEmpty() && it != "null" }
                val before = plan.focusSubject(today, state)?.optString("name") ?: "按原计划"
                val after = if (key == null) "按原计划" else subjectName(key)
                AiProposedAction(
                    type = type,
                    params = params.put("subjectKey", key ?: JSONObject.NULL),
                    summary = if (key == null) "切回原计划" else "切换主攻科目为「$after」",
                    detail = "$before → $after",
                    targetDate = today,
                )
            }
            "set_subject_window" -> {
                val key = raw.optString("subjectKey").trim()
                val start = raw.optString("start").trim()
                val end = raw.optString("end").trim()
                if (key !in subjectsByKey || !CheckinCore.validDate(start) || !CheckinCore.validDate(end)) return null
                val old = plan.subjectWindow(subjectsByKey[key]!!, state)
                AiProposedAction(
                    type = type,
                    params = params.put("subjectKey", key).put("start", start).put("end", end),
                    summary = "调整 ${subjectName(key)} 计划时间窗",
                    detail = "${old.getString("s")} ~ ${old.getString("e")} → $start ~ $end",
                )
            }
            "set_exam_date" -> {
                val date = raw.optString("date").trim()
                if (!CheckinCore.validDate(date)) return null
                val before = plan.exam(state)
                AiProposedAction(
                    type = type,
                    params = params.put("date", date),
                    summary = "修改初试日期",
                    detail = "$before → $date",
                    targetDate = date,
                )
            }
            "set_word_settings" -> {
                val hasBase = raw.has("wordBase") && !raw.isNull("wordBase")
                val hasGoal = raw.has("wordGoal") && !raw.isNull("wordGoal")
                if (!hasBase && !hasGoal) return null
                val settings = state.obj("settings")
                val parts = mutableListOf<String>()
                if (hasBase) parts.add("起始已背 ${settings.optInt("wordBase", CheckinCore.DEFAULT_WORD_BASE)} → ${raw.optInt("wordBase")}")
                if (hasGoal) parts.add("第一轮目标 ${settings.optInt("wordGoal", CheckinCore.DEFAULT_WORD_GOAL)} → ${raw.optInt("wordGoal")}")
                AiProposedAction(
                    type = type,
                    params = params,
                    summary = "调整单词目标设置",
                    detail = parts.joinToString(" · "),
                )
            }
            "add_recurring_task" -> {
                val name = raw.optString("name").trim()
                val fromDate = raw.optString("fromDate").ifBlank { today }
                if (name.isEmpty()) return null
                AiProposedAction(
                    type = type,
                    params = params.put("name", name).put("fromDate", fromDate),
                    summary = "新增每日固定任务「$name」",
                    detail = "自 $fromDate 起生效",
                    targetDate = fromDate,
                )
            }
            "retire_recurring_task" -> {
                val name = raw.optString("name").trim()
                if (name.isEmpty()) return null
                AiProposedAction(
                    type = type,
                    params = params.put("name", name),
                    summary = "停用每日固定任务「$name」",
                    detail = "过去记录保留，后续不再显示",
                    destructive = true,
                    selected = false,
                )
            }
            else -> null
        }
    }
}

internal object AiActionExecutor {
    fun applyBatch(
        originalState: JSONObject,
        plan: StudyPlan,
        today: String,
        actions: List<AiProposedAction>,
        now: Long = System.currentTimeMillis(),
    ): AiBatchResult {
        val working = originalState.copyJson()
        val outcomes = mutableListOf<AiActionOutcome>()
        var anyApplied = false
        actions.forEach { proposal ->
            val rollback = captureRollback(working, proposal, today)
            try {
                applyOne(working, plan, today, proposal, now)
                anyApplied = true
                outcomes.add(AiActionOutcome(proposal.id, true, "已执行"))
            } catch (e: Exception) {
                rollback()
                outcomes.add(AiActionOutcome(proposal.id, false, e.message ?: "执行失败"))
            }
        }
        return AiBatchResult(state = if (anyApplied) working else null, outcomes = outcomes)
    }

    /** Copies only the small subtree an action touches instead of cloning the full database. */
    private fun captureRollback(state: JSONObject, proposal: AiProposedAction, today: String): () -> Unit {
        val p = proposal.params
        val prevUpd = if (state.has("upd")) state.get("upd") else null
        fun restoreUpd() {
            if (prevUpd == null) state.remove("upd") else state.put("upd", prevUpd)
        }
        return when (proposal.type) {
            "set_task_done", "add_custom_task", "set_hours", "adjust_hours",
            "set_words", "adjust_words", "update_daily_review", "delete_custom_task" -> {
                val date = p.optString("date").ifBlank { today }
                val days = state.optJSONObject("days")
                val hadDays = days != null
                val prevDay = days?.optJSONObject(date)?.copyJson()
                val prevUndo = if (proposal.type == "delete_custom_task") state.optJSONObject("_undo")?.copyJson() else null
                val hadUndo = state.has("_undo")
                val restore = {
                    if (!hadDays) state.remove("days")
                    else {
                        val d = state.optJSONObject("days") ?: JSONObject().also { state.put("days", it) }
                        if (prevDay == null) d.remove(date) else d.put(date, prevDay)
                    }
                    if (proposal.type == "delete_custom_task") {
                        if (!hadUndo) state.remove("_undo") else if (prevUndo != null) state.put("_undo", prevUndo)
                    }
                    restoreUpd()
                }
                restore
            }
            "update_week_goal", "add_week_extra_task", "update_week_review" -> {
                val week = p.optString("week").ifBlank { StudyPlan.monday(today) }
                val weeks = state.optJSONObject("weeks")
                val hadWeeks = weeks != null
                val prevWeek = weeks?.optJSONObject(week)?.copyJson()
                val restore = {
                    if (!hadWeeks) state.remove("weeks")
                    else {
                        val w = state.optJSONObject("weeks") ?: JSONObject().also { state.put("weeks", it) }
                        if (prevWeek == null) w.remove(week) else w.put(week, prevWeek)
                    }
                    restoreUpd()
                }
                restore
            }
            "set_chapter_done", "set_chapter_first_date", "complete_first_round" -> {
                val ch = state.optJSONObject("ch")?.copyJson()
                val cf = state.optJSONObject("cf")?.copyJson()
                val ce = state.optJSONObject("ce")?.copyJson()
                val cd = state.optJSONObject("cd")?.copyJson()
                val restore = {
                    if (ch == null) state.remove("ch") else state.put("ch", ch)
                    if (cf == null) state.remove("cf") else state.put("cf", cf)
                    if (ce == null) state.remove("ce") else state.put("ce", ce)
                    if (cd == null) state.remove("cd") else state.put("cd", cd)
                    restoreUpd()
                }
                restore
            }
            "use_makeup" -> {
                val mk = state.optJSONArray("mk")?.let { JSONArray(it.toString()) }
                val restore = {
                    if (mk == null) state.remove("mk") else state.put("mk", mk)
                    restoreUpd()
                }
                restore
            }
            "add_mock_score" -> {
                val scores = state.optJSONArray("scores")?.let { JSONArray(it.toString()) }
                val restore = {
                    if (scores == null) state.remove("scores") else state.put("scores", scores)
                    restoreUpd()
                }
                restore
            }
            "select_study_focus", "set_subject_window", "set_exam_date", "set_word_settings" -> {
                val settings = state.optJSONObject("settings")?.copyJson()
                val restore = {
                    if (settings == null) state.remove("settings") else state.put("settings", settings)
                    restoreUpd()
                }
                restore
            }
            else -> {
                val snapshot = state.copyJson()
                val restore = {
                    state.namesList().forEach { state.remove(it) }
                    snapshot.namesList().forEach { state.put(it, snapshot.get(it)) }
                }
                restore
            }
        }
    }

    private fun applyOne(
        state: JSONObject,
        plan: StudyPlan,
        today: String,
        proposal: AiProposedAction,
        now: Long,
    ) {
        val p = proposal.params
        val subjectsByKey = plan.subjects.associateBy { it.getString("k") }

        when (proposal.type) {
            "set_task_done" -> {
                val date = p.optString("date").ifBlank { today }
                val taskId = p.optString("taskId").trim()
                val done = p.optBoolean("done", true)
                require(taskId.isNotEmpty()) { "任务 ID 不能为空" }
                editDayRecord(state, date, today, now) { day ->
                    val current = plan.isDone(day, taskId)
                    if (current != done) plan.toggle(day, taskId)
                }
            }
            "add_custom_task" -> {
                val date = p.optString("date").ifBlank { today }
                val name = p.optString("name").trim()
                val done = p.optBoolean("done", false)
                require(name.isNotEmpty() && name.length <= 200) { "任务名须为 1–200 字" }
                editDayRecord(state, date, today, now) { day ->
                    require(name !in plan.recurringTasksOn(state, date)) { "当天已有同名固定任务" }
                    val tasks = day.arr("c")
                    require(tasks.values().none { (it as JSONObject).optString("n") == name }) { "任务已存在" }
                    day.put("c", tasks.put(JSONObject().put("n", name).put("d", done)))
                }
            }
            "delete_custom_task" -> {
                val date = p.optString("date").ifBlank { today }
                val taskId = p.optString("taskId").trim()
                editDayRecord(state, date, today, now) { day ->
                    plan.deleteCustomTask(day, taskId)
                }
                val undo = state.optJSONObject("_undo")
                if (undo != null && undo.optString("task") == taskId && undo.optString("date") == date) {
                    state.remove("_undo")
                }
            }
            "set_hours" -> {
                val date = p.optString("date").ifBlank { today }
                val subject = p.optString("subject").trim()
                val value = p.optDouble("hours", Double.NaN)
                require(value.isFinite() && value in 0.0..24.0) { "时长须在 0–24 小时之间" }
                editDayRecord(state, date, today, now) { day ->
                    val updated = CheckinCore.setHours(day, subject, value)
                    day.put("h", updated.get("h")).put("sh", updated.get("sh"))
                }
            }
            "adjust_hours" -> {
                val date = p.optString("date").ifBlank { today }
                val subject = p.optString("subject").trim()
                val delta = p.optDouble("delta", Double.NaN)
                require(delta.isFinite()) { "时长增量无效" }
                editDayRecord(state, date, today, now) { day ->
                    val value = (day.obj("sh").optDouble(subject, 0.0) + delta).coerceIn(0.0, 24.0)
                    val updated = CheckinCore.setHours(day, subject, value)
                    day.put("h", updated.get("h")).put("sh", updated.get("sh"))
                }
            }
            "set_words" -> {
                val date = p.optString("date").ifBlank { today }
                val hasNew = p.has("newWords") && !p.isNull("newWords")
                val hasReview = p.has("reviewWords") && !p.isNull("reviewWords")
                require(hasNew || hasReview) { "缺少单词数量" }
                editDayRecord(state, date, today, now) { day ->
                    val w = day.obj("w")
                    if (hasNew) {
                        val n = p.optInt("newWords", -1)
                        require(n in 0..2000) { "新词数须为 0–2000 的整数" }
                        w.put("n", n)
                    }
                    if (hasReview) {
                        val r = p.optInt("reviewWords", -1)
                        require(r in 0..2000) { "复习词数须为 0–2000 的整数" }
                        w.put("r", r)
                    }
                    day.put("w", w)
                }
            }
            "adjust_words" -> {
                val date = p.optString("date").ifBlank { today }
                val hasNew = p.has("newDelta") && !p.isNull("newDelta")
                val hasReview = p.has("reviewDelta") && !p.isNull("reviewDelta")
                require(hasNew || hasReview) { "缺少单词增减量" }
                fun strictDelta(key: String, label: String): Int {
                    val v = p.opt(key)
                    require(v is Number) { "${label}增减量须为 -2000 至 2000 的整数" }
                    val d = v.toDouble()
                    require(d.isFinite() && d == d.toInt().toDouble() && v.toInt() in -2000..2000) {
                        "${label}增减量须为 -2000 至 2000 的整数"
                    }
                    return v.toInt()
                }
                val newDelta = if (hasNew) strictDelta("newDelta", "新词") else 0
                val reviewDelta = if (hasReview) strictDelta("reviewDelta", "复习词") else 0
                editDayRecord(state, date, today, now) { day ->
                    val w = day.obj("w")
                    if (hasNew) w.put("n", (w.optInt("n", 0) + newDelta).coerceIn(0, 2000))
                    if (hasReview) w.put("r", (w.optInt("r", 0) + reviewDelta).coerceIn(0, 2000))
                    day.put("w", w)
                }
            }
            "update_daily_review" -> {
                val date = p.optString("date").ifBlank { today }
                editDayRecord(state, date, today, now) { day ->
                    val rw = day.obj("rw")
                    if (p.has("doneText") && !p.isNull("doneText")) rw.put("g", p.optString("doneText"))
                    if (p.has("stuckText") && !p.isNull("stuckText")) rw.put("s", p.optString("stuckText"))
                    if (p.has("nextText") && !p.isNull("nextText")) rw.put("n", p.optString("nextText"))
                    day.put("rw", rw)
                }
            }
            "set_chapter_done" -> {
                val key = p.optString("subjectKey").trim()
                val subject = subjectsByKey[key] ?: error("科目不存在：$key")
                val index = p.optInt("index", -1)
                val done = p.optBoolean("done", true)
                val date = p.optString("date").ifBlank { today }
                require(CheckinCore.validDate(date) && date <= today) { "章节完成日期不能晚于今天" }
                require(index in 0 until subject.arr("ch").length()) { "章节索引无效" }
                val alreadyDone = state.obj("ch").arr(key).optBoolean(index)
                if (alreadyDone != done) {
                    toggleChapter(state, subject, index, date)
                }
            }
            "set_chapter_first_date" -> {
                val key = p.optString("subjectKey").trim()
                require(key in subjectsByKey) { "科目不存在：$key" }
                val date = p.optString("date").trim()
                require(CheckinCore.validDate(date) && date <= today) { "首轮日期不能晚于今天" }
                setChapterFirstDate(state, key, date)
            }
            "complete_first_round" -> {
                val key = p.optString("subjectKey").trim()
                val subject = subjectsByKey[key] ?: error("科目不存在：$key")
                val date = p.optString("date").ifBlank { today }
                require(CheckinCore.validDate(date) && date <= today) { "完成日期不能晚于今天" }
                completeFirstRound(state, subject)
                val cf = state.obj("cf")
                if (!cf.has(key)) state.put("cf", cf.put(key, date))
                state.put("ce", state.obj("ce").put(key, date))
            }
            "use_makeup" -> {
                val date = p.optString("date").trim()
                plan.useMakeup(date, state, today)
            }
            "add_mock_score" -> {
                val date = p.optString("date").ifBlank { today }
                require(CheckinCore.validDate(date) && date <= today) { "考试日期须为今天或过去" }
                val name = p.optString("name").trim()
                require(name.length <= 200) { "卷子名称请控制在 200 字以内" }
                val total = p.optDouble("total", Double.NaN)
                require(total.isFinite() && total in 0.0..300.0) { "总分须为 0–300" }
                val rawParts = p.optJSONObject("parts") ?: JSONObject()
                val map = rawParts.namesList().associateWith { key ->
                    val v = rawParts.opt(key)
                    if (v == null || v === JSONObject.NULL) "" else v.toString()
                }
                val normalized = ScoreEntry.normalizeParts(map, total)
                val entry = JSONObject()
                    .put("id", java.util.UUID.randomUUID().toString())
                    .put("d", date)
                    .put("n", name)
                    .put("tot", total)
                    .put("p", normalized)
                state.put("scores", state.arr("scores").put(entry))
            }
            "update_week_goal" -> {
                val rawWeek = p.optString("week").ifBlank { StudyPlan.monday(today) }
                require(CheckinCore.validDate(rawWeek)) { "周日期无效" }
                val week = StudyPlan.monday(rawWeek)
                require(week <= StudyPlan.monday(today)) { "未来周目标只读" }
                val idx = p.optInt("index", -1)
                require(idx in 0..2) { "周目标序号须为 0–2" }
                val weeks = state.obj("weeks")
                val record = weeks.optJSONObject(week) ?: StudyPlan.week()
                if (p.has("text") && !p.isNull("text")) {
                    val must = record.arr("must")
                    must.put(idx, p.optString("text"))
                    record.put("must", must)
                }
                if (p.has("done") && !p.isNull("done")) {
                    val md = record.arr("md")
                    md.put(idx, p.optBoolean("done"))
                    record.put("md", md)
                }
                record.put("u", now)
                weeks.put(week, record)
                state.put("weeks", weeks)
            }
            "add_week_extra_task" -> {
                val rawWeek = p.optString("week").ifBlank { StudyPlan.monday(today) }
                require(CheckinCore.validDate(rawWeek)) { "周日期无效" }
                val week = StudyPlan.monday(rawWeek)
                require(week <= StudyPlan.monday(today)) { "未来周目标只读" }
                val name = p.optString("name").trim()
                require(name.isNotEmpty() && name.length <= 200) { "任务名须为 1–200 字" }
                val weeks = state.obj("weeks")
                val record = weeks.optJSONObject(week) ?: StudyPlan.week()
                val ex = record.arr("ex")
                ex.put(JSONObject().put("n", name).put("d", p.optBoolean("done", false)))
                record.put("ex", ex).put("u", now)
                weeks.put(week, record)
                state.put("weeks", weeks)
            }
            "update_week_review" -> {
                val rawWeek = p.optString("week").ifBlank { StudyPlan.monday(today) }
                require(CheckinCore.validDate(rawWeek)) { "周日期无效" }
                val week = StudyPlan.monday(rawWeek)
                require(week <= StudyPlan.monday(today)) { "未来周目标只读" }
                val weeks = state.obj("weeks")
                val record = weeks.optJSONObject(week) ?: StudyPlan.week()
                record.put("review", p.optString("text")).put("u", now)
                weeks.put(week, record)
                state.put("weeks", weeks)
            }
            "select_study_focus" -> {
                val key = if (p.isNull("subjectKey")) null else p.optString("subjectKey").trim().takeIf { it.isNotEmpty() && it != "null" }
                plan.selectFocus(state, key, today)
            }
            "set_subject_window" -> {
                val key = p.optString("subjectKey").trim()
                require(key in subjectsByKey) { "科目不存在：$key" }
                val start = p.optString("start").trim()
                val end = p.optString("end").trim()
                setSubjectWindow(state, key, start, end)
            }
            "set_exam_date" -> {
                val date = p.optString("date").trim()
                require(CheckinCore.validDate(date) && date >= plan.start && date <= "2028-08-31") {
                    "初试日期须在 ${plan.start} 至 2028-08-31 之间"
                }
                val settings = state.obj("settings")
                settings.put("exam", date)
                state.put("settings", settings)
            }
            "set_word_settings" -> {
                val settings = state.obj("settings")
                val base = if (p.has("wordBase") && !p.isNull("wordBase")) p.optInt("wordBase", -1)
                else settings.optInt("wordBase", CheckinCore.DEFAULT_WORD_BASE)
                val goal = if (p.has("wordGoal") && !p.isNull("wordGoal")) p.optInt("wordGoal", -1)
                else settings.optInt("wordGoal", CheckinCore.DEFAULT_WORD_GOAL)
                require(base in 0..20000) { "单词基数须为 0–20000 的整数" }
                require(goal in 1..50000) { "单词目标须为 1–50000 的整数" }
                require(base < goal) { "起始已背须小于第一轮目标" }
                settings.put("wordBase", base).put("wordGoal", goal)
                state.put("settings", settings)
            }
            "add_recurring_task" -> {
                val name = p.optString("name").trim()
                val fromDate = p.optString("fromDate").ifBlank { today }
                require(name.isNotEmpty()) { "任务名不能为空" }
                require(CheckinCore.validDate(fromDate)) { "生效日期无效" }
                StudyPlan.addRecurringTask(state, name, fromDate)
            }
            "retire_recurring_task" -> {
                val name = p.optString("name").trim()
                require(name.isNotEmpty()) { "任务名不能为空" }
                StudyPlan.retireRecurringTask(state, name)
            }
            else -> error("未知操作类型：${proposal.type}")
        }
        state.put("upd", now)
    }
}
