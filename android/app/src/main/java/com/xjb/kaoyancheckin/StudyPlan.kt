package com.xjb.kaoyancheckin

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.time.DayOfWeek

data class StudyTask(val id: String, val label: String, val tag: String)

private data class PhaseTaskSpec(
    val id: String,
    val label: String,
    val tag: String,
    val min: Int,
    val from: String?,
)

private data class PhaseSpec(
    val raw: JSONObject,
    val id: String,
    val start: String,
    val end: String,
    val name: String,
    val goalHours: Double,
    val fs: Int,
    val tasks: List<PhaseTaskSpec>,
)

class StudyPlan(val data: JSONObject) {
    val start: String = data.getString("START")
    val historyStart: String = data.getString("HISTORY_START")
    val subjects: List<JSONObject> = data.arr("SUBJ").values().map { it as JSONObject }
    val milestones: List<JSONArray> = data.arr("MILES").values().map { it as JSONArray }
    private val focusSubjects = subjects.filter { it.has("taskId") }.associateBy { it.getString("taskId") }
    private val focusTaskSpecs = focusSubjects.mapValues { (taskId, subject) ->
        PhaseTaskSpec(taskId, "${subject.getString("name")} · 教材/提纲 + 章节真题", "西综", min = 0, from = null)
    }
    private val legacyPhaseSpec = parsePhaseSpec(data.obj("LEGACY_PHASE"))
    private val phaseSpecs = data.arr("PHASES").values().map { parsePhaseSpec(it as JSONObject) }
    private val ph4Spec = parsePhaseSpec(data.obj("PH4"))
    private val ph5Spec = parsePhaseSpec(data.obj("PH5"))
    private val defaultPhaseSpec = phaseSpecs.first()

    private fun parsePhaseSpec(obj: JSONObject): PhaseSpec {
        val rawTasks = obj.arr("tasks")
        val tasks = ArrayList<PhaseTaskSpec>(rawTasks.length())
        for (i in 0 until rawTasks.length()) {
            val t = rawTasks.getJSONObject(i)
            tasks.add(
                PhaseTaskSpec(
                    id = t.getString("id"),
                    label = t.getString("label"),
                    tag = t.getString("tag"),
                    min = t.optInt("min", 0),
                    from = if (t.has("from")) t.getString("from") else null,
                ),
            )
        }
        return PhaseSpec(
            raw = obj,
            id = obj.optString("id"),
            start = obj.optString("s"),
            end = obj.optString("e"),
            name = obj.optString("name"),
            goalHours = obj.optDouble("gh", 1.5).let { if (it == 0.0) 1.5 else it },
            fs = obj.optInt("fs", 0),
            tasks = tasks,
        )
    }

    private fun calendarPhaseSpec(date: String, exam: String): PhaseSpec {
        if (date < start) return legacyPhaseSpec
        if (date >= exam) return ph5Spec
        for (spec in phaseSpecs) {
            if (date >= spec.start && date <= spec.end) return spec
        }
        if (date >= "2027-12-01" && date < exam) return ph4Spec
        return defaultPhaseSpec
    }

    private fun phaseTasks(spec: PhaseSpec, focus: JSONObject?): List<PhaseTaskSpec> {
        if (focus == null) return spec.tasks
        val task = focusTaskSpecs[focus.getString("taskId")] ?: return spec.tasks
        val originalIndex = spec.tasks.indexOfFirst { it.id in focusSubjects }
        val updated = spec.tasks.filterNot { it.id in focusSubjects }.toMutableList()
        updated.add(if (originalIndex < 0) updated.size else originalIndex, task)
        return updated
    }

    fun exam(state: JSONObject): String = state.obj("settings").optString("exam", "2027-12-25")
    fun phase(date: String, state: JSONObject): JSONObject {
        val phase = calendarPhase(date, state)
        val focus = focusSubject(date, state) ?: return phase
        val task = focusTask(focus)
        val tasks = phase.arr("tasks").values().filterIsInstance<JSONObject>()
        val originalIndex = tasks.indexOfFirst { it.getString("id") in focusSubjects }
        val updated = tasks.filterNot { it.getString("id") in focusSubjects }.toMutableList()
        updated.add(if (originalIndex < 0) updated.size else originalIndex, task)
        return phase.put("tasks", JSONArray(updated)).put("name", "主攻 · ${focus.getString("name")}")
    }

    private fun calendarPhase(date: String, state: JSONObject): JSONObject {
        val exam = exam(state)
        val spec = calendarPhaseSpec(date, exam)
        val copy = spec.raw.copyJson()
        if (date >= exam) return copy.put("s", exam).put("e", "2028-08-31")
        if (spec === ph4Spec && date >= "2027-12-01" && date < exam) {
            return copy.put("s", "2027-12-01").put("e", addDays(exam, -1))
        }
        return copy
    }

    internal fun subjectWindow(subject: JSONObject, state: JSONObject): JSONObject {
        val window = subjectSchedule(state).obj("windows").optJSONObject(subject.getString("k")) ?: return subject
        return subject.copyJson().put("s", window.getString("s")).put("e", window.getString("e"))
    }

    internal fun focusSubject(date: String, state: JSONObject): JSONObject? {
        if (date < start || date >= exam(state)) return null
        val key = subjectFocusEntry(state, date) ?: return null
        return subjects.firstOrNull { it.has("taskId") && it.getString("k") == key }
    }

    internal fun selectFocus(state: JSONObject, key: String?, today: String) {
        require(today >= start && today < exam(state)) { "当前日期不在初试学习计划内" }
        if (key != null) {
            val subject = subjects.firstOrNull { it.has("taskId") && it.getString("k") == key } ?: error("科目不存在")
            require(chapterDone(subject, state) < subject.arr("ch").length()) { "这科第一轮已完成" }
            val window = subjectWindow(subject, state)
            val initialStart = LocalDate.parse(window.getString("s"))
            val current = LocalDate.parse(today)
            if (current < initialStart) {
                val initialEnd = LocalDate.parse(window.getString("e"))
                val shiftedEnd = initialEnd.minusDays(ChronoUnit.DAYS.between(current, initialStart))
                setSubjectWindow(state, key, today, shiftedEnd.toString())
            }
        }
        setSubjectFocus(state, key, today)
    }

    private fun focusTask(subject: JSONObject): JSONObject = JSONObject()
        .put("id", subject.getString("taskId")).put("tag", "西综")
        .put("label", "${subject.getString("name")} · 教材/提纲 + 章节真题")

    // Web ch is keyed by subject and zero-based chapter index, not by chapter name.
    fun chapterDone(subject: JSONObject, state: JSONObject): Int {
        val flags = state.obj("ch").arr(subject.getString("k"))
        return (0 until subject.arr("ch").length()).count { flags.optBoolean(it) }
    }

    fun goalHours(date: String, state: JSONObject, today: String): Double =
        if (date < start && (date >= today || state.obj("days").optJSONObject(date) == null)) 0.0
        else calendarPhaseSpec(date, exam(state)).goalHours

    fun tasks(date: String, state: JSONObject, today: String): List<StudyTask> {
        val record = state.obj("days").optJSONObject(date)
        val beforePlan = date < start && (date >= today || record == null)
        val tasks = mutableListOf<StudyTask>()
        if (!beforePlan) {
            val exam = exam(state)
            val focus = focusSubject(date, state)
            val specTasks = phaseTasks(calendarPhaseSpec(date, exam), focus)
            specTasks.forEach { t ->
                if (t.from == null || date >= t.from) tasks.add(StudyTask(t.id, t.label, t.tag))
            }
            // A switch during the day keeps already checked subject tasks visible under their own IDs.
            if (record != null && date >= start && date < exam && subjectFocusEntry(state, date) != null) {
                val shownIds = tasks.mapTo(HashSet()) { it.id }
                focusTaskSpecs.forEach { (id, spec) ->
                    if (id !in shownIds && isDone(record, id)) {
                        tasks.add(StudyTask(id, spec.label, spec.tag))
                    }
                }
            }
        }
        val recurring = recurringTasksOn(state, date)
        recurring.forEach { name -> tasks.add(StudyTask("r:$name", name, "自定义")) }
        record?.optJSONArray("c")?.let { custom ->
            for (i in 0 until custom.length()) {
                val obj = custom.opt(i) as? JSONObject ?: continue
                val n = obj.optString("n")
                if (n.isNotEmpty() && n !in recurring) tasks.add(StudyTask("c:$n", n, "自定义"))
            }
        }
        return tasks
    }

    internal fun recurringTasksOn(state: JSONObject, date: String): Set<String> {
        val skipped = state.obj("days").optJSONObject(date)?.arr("sk")?.values()?.toSet().orEmpty()
        val starts = state.obj("recurFrom")
        return state.arr("recur").values().filterIsInstance<String>().filterTo(linkedSetOf()) { name ->
            date >= starts.optString(name, "") && name !in skipped
        }
    }

    fun isDone(record: JSONObject?, id: String): Boolean = if (id.startsWith("r:") || id.startsWith("c:")) {
        record?.arr("c")?.values()?.any { it is JSONObject && it.optString("n") == id.substring(2) && it.optBoolean("d") } == true
    } else record?.obj("t")?.optBoolean(id) == true

    fun toggle(record: JSONObject, id: String) {
        if (id.startsWith("r:")) {
            val name = id.substring(2)
            removeSkipped(record, name)
            val custom = record.arr("c")
            val index = (0 until custom.length()).firstOrNull { (custom.opt(it) as? JSONObject)?.optString("n") == name }
            if (index == null) {
                custom.put(JSONObject().put("n", name).put("d", true))
                record.put("c", custom)
            } else {
                val task = custom.getJSONObject(index)
                if (task.optBoolean("d")) {
                    val remaining = JSONArray()
                    for (i in 0 until custom.length()) if (i != index) remaining.put(custom.get(i))
                    record.put("c", remaining)
                } else {
                    task.put("d", true)
                }
            }
        } else if (id.startsWith("c:")) {
            val name = id.substring(2)
            val custom = record.arr("c")
            val task = custom.values().filterIsInstance<JSONObject>().firstOrNull { it.optString("n") == name }
            if (task == null) {
                custom.put(JSONObject().put("n", name).put("d", true))
                record.put("c", custom)
            } else {
                task.put("d", !task.optBoolean("d"))
            }
        } else {
            val t = record.obj("t").put(id, !record.obj("t").optBoolean(id))
            record.put("t", t)
        }
    }

    fun deleteCustomTask(record: JSONObject, id: String) {
        require(id.startsWith("c:") || id.startsWith("r:")) { "只能删除自定义任务" }
        val name = id.substring(2)
        val remaining = JSONArray()
        record.arr("c").values().filterIsInstance<JSONObject>()
            .filter { it.optString("n") != name }
            .forEach { remaining.put(it) }
        record.put("c", remaining)
        if (id.startsWith("r:")) {
            val skipped = record.arr("sk")
            if (name !in skipped.values()) skipped.put(name)
            record.put("sk", skipped)
        }
    }

    private fun removeSkipped(record: JSONObject, name: String) {
        val current = record.optJSONArray("sk") ?: return
        val remaining = JSONArray()
        current.values().filterIsInstance<String>().filter { it != name }.forEach { remaining.put(it) }
        if (remaining.length() == 0) record.remove("sk") else record.put("sk", remaining)
    }

    fun copyPreviousWeekGoals(state: JSONObject, week: String, now: Long = System.currentTimeMillis()): Boolean {
        val previous = state.obj("weeks").optJSONObject(addDays(week, -7)) ?: return false
        val target = state.obj("weeks").optJSONObject(week) ?: week()
        target.put("must", JSONArray(previous.arr("must").toString()))
            .put("md", JSONArray().put(false).put(false).put(false))
            .put("u", now)
        state.obj("weeks").put(week, target)
        return true
    }

    fun anyDone(record: JSONObject?): Boolean = record != null &&
        (record.obj("t").namesList().any { record.obj("t").optBoolean(it) } || record.arr("c").values().any { (it as JSONObject).optBoolean("d") })

    fun minCount(date: String, state: JSONObject): Int {
        val record = state.obj("days").optJSONObject(date)
        val spec = calendarPhaseSpec(date, exam(state))
        if (spec.fs == 1) return if (anyDone(record)) 1 else 0
        val tObj = record?.optJSONObject("t") ?: return 0
        var count = 0
        for (t in spec.tasks) {
            if (t.min == 1 && (t.from == null || date >= t.from) && tObj.optBoolean(t.id)) count++
        }
        return count
    }

    fun makeupLeft(month: String, state: JSONObject): Int = (2 - state.arr("mk").values().count { (it as String).startsWith(month) }).coerceAtLeast(0)
    fun isMakeup(date: String, state: JSONObject): Boolean = state.arr("mk").values().contains(date)
    fun minRequired(date: String, state: JSONObject): Int {
        val spec = calendarPhaseSpec(date, exam(state))
        if (spec.fs == 1) return 1
        var count = 0
        for (t in spec.tasks) {
            if (t.min == 1 && (t.from == null || date >= t.from)) count++
        }
        return count.coerceAtLeast(1)
    }

    fun satisfied(date: String, state: JSONObject): Boolean {
        val spec = calendarPhaseSpec(date, exam(state))
        if (spec.fs == 1) return anyDone(state.obj("days").optJSONObject(date))
        return minCount(date, state) >= minRequired(date, state) || isMakeup(date, state)
    }

    fun useMakeup(date: String, state: JSONObject, today: String) {
        require(date >= start && date < today && calendarPhaseSpec(date, exam(state)).fs != 1 && !satisfied(date, state)) { "这天无需补签或不能补签" }
        require(makeupLeft(date.take(7), state) > 0) { "本月补签卡已用完" }
        state.arr("mk").put(date)
    }

    fun streak(state: JSONObject, today: String): Int {
        val examDate = exam(state)
        val mkArr = state.optJSONArray("mk")
        val makeupSet = if (mkArr != null && mkArr.length() > 0) {
            HashSet<String>(mkArr.length()).also { set ->
                for (i in 0 until mkArr.length()) mkArr.optString(i).takeIf(String::isNotEmpty)?.let(set::add)
            }
        } else emptySet()
        val daysObj = state.optJSONObject("days")
        fun satisfiedFast(d: String): Boolean {
            val spec = calendarPhaseSpec(d, examDate)
            if (spec.fs == 1) return anyDone(daysObj?.optJSONObject(d))
            if (d in makeupSet) return true
            val tObj = daysObj?.optJSONObject(d)?.optJSONObject("t") ?: return false
            var done = 0
            var req = 0
            for (t in spec.tasks) {
                if (t.min == 1 && (t.from == null || d >= t.from)) {
                    req++
                    if (tObj.optBoolean(t.id)) done++
                }
            }
            return done >= req.coerceAtLeast(1)
        }
        var date = if (satisfiedFast(today)) today else addDays(today, -1)
        var count = 0
        while (count < 999 && satisfiedFast(date)) { count++; date = addDays(date, -1) }
        return count
    }

    companion object {
        @Volatile private var cachedPlan: StudyPlan? = null
        internal fun cached(context: android.content.Context): StudyPlan = cachedPlan ?: synchronized(this) {
            cachedPlan ?: StudyPlan(
                JSONObject(context.applicationContext.assets.open("plan.json").bufferedReader().use { it.readText() }),
            ).also { cachedPlan = it }
        }

        fun addDays(date: String, days: Long): String = LocalDate.parse(date).plusDays(days).toString()
        fun monday(date: String): String = LocalDate.parse(date).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).toString()
        fun nextWithinLimit(date: String, limit: String, days: Long): String? =
            addDays(date, days).takeIf { it <= limit }
        fun day(): JSONObject = JSONObject("""{"t":{},"c":[],"h":0,"sh":{},"rw":{"g":"","s":"","n":""},"u":0}""")
        fun week(): JSONObject = JSONObject("""{"must":["","",""],"md":[false,false,false],"ex":[],"review":"","u":0}""")

        fun addRecurringTask(state: JSONObject, name: String, fromDate: String = CheckinCore.today()) {
            require(name.length <= 200) { "任务名请控制在 200 字以内" }
            val recur = state.arr("recur")
            require(name !in recur.values()) { "任务已存在" }
            recur.put(name)
            state.put("recur", recur)
            state.put("recurFrom", state.obj("recurFrom").put(name, fromDate))
        }

        fun retireRecurringTask(state: JSONObject, name: String) {
            if (name !in state.arr("recur").values()) return
            val start = state.obj("recurFrom").optString(name, "")
            state.put("recur", JSONArray(state.arr("recur").values().filter { it != name }))
            state.optJSONObject("recurFrom")?.let { from ->
                from.remove(name)
                if (from.length() == 0) state.remove("recurFrom")
            }
            val days = state.optJSONObject("days") ?: return
            days.namesList().forEach { date ->
                if (date < start) return@forEach
                val day = days.optJSONObject(date) ?: return@forEach
                if (name in day.arr("sk").values()) return@forEach
                val custom = day.optJSONArray("c") ?: return@forEach
                val remaining = JSONArray()
                var changed = false
                custom.values().filterIsInstance<JSONObject>().forEach { item ->
                    if (item.optString("n") == name && !item.optBoolean("d")) changed = true
                    else remaining.put(item)
                }
                if (changed) day.put("c", remaining)
            }
        }
    }
}
