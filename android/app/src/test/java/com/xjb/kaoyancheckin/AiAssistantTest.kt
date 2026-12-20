package com.xjb.kaoyancheckin

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File

class AiAssistantTest {
    private lateinit var plan: StudyPlan

    @Before
    fun setUp() {
        val rawPlan = File("src/main/assets/plan.json").readText(Charsets.UTF_8)
        plan = StudyPlan(JSONObject(rawPlan))
    }

    @Test
    fun urlNormalizationAndCleartextDetection() {
        assertEquals("https://api.openai.com/v1/chat/completions", AiUrl.chatCompletionsUrl("https://api.openai.com/v1"))
        assertEquals("https://api.openai.com/v1/chat/completions", AiUrl.chatCompletionsUrl("https://api.openai.com/v1/"))
        assertEquals("https://api.openai.com/v1/chat/completions", AiUrl.chatCompletionsUrl("https://api.openai.com/v1/chat/completions"))
        assertEquals("http://192.168.1.10:11434/v1/models", AiUrl.modelsUrl("http://192.168.1.10:11434/v1/chat/completions"))
        assertTrue(AiUrl.isCleartextHttp("http://localhost:11434/v1"))
        assertFalse(AiUrl.isCleartextHttp("https://api.deepseek.com/v1"))
        assertNull(AiUrl.normalizeBaseUrl("api.openai.com/v1"))
        assertNull(AiUrl.normalizeBaseUrl(""))
    }

    @Test
    fun openAiClientParsesContentAndModelsAndErrors() {
        val reply = OpenAiCompatibleClient.parseChatContent(
            """{"choices":[{"message":{"role":"assistant","content":"{\"reply\":\"好的\",\"actions\":[]}"}}]}""",
        )
        assertEquals("""{"reply":"好的","actions":[]}""", reply)

        val partsReply = OpenAiCompatibleClient.parseChatContent(
            """{"choices":[{"message":{"content":[{"type":"text","text":"line1"},{"type":"text","text":"line2"}]}}]}""",
        )
        assertEquals("line1\nline2", partsReply)

        val models = OpenAiCompatibleClient.parseModelIds(
            """{"data":[{"id":"gpt-4o-mini"},{"id":"deepseek-chat"},{"id":"gpt-4o-mini"}]}""",
        )
        assertEquals(listOf("deepseek-chat", "gpt-4o-mini"), models)

        val err = OpenAiCompatibleClient.formatHttpError(401, """{"error":{"message":"bad key"}}""")
        assertTrue(err.contains("API Key"))
        assertTrue(err.contains("bad key"))
    }

    @Test
    fun parserHandlesThinkTagsFencesPlainTextAndDestructiveDefault() {
        val state = CheckinCore.emptyState()
        val today = "2026-11-10"
        val raw = """
            <think>用户想记录单词并停用固定任务</think>
            ```json
            {
              "reply": "已整理好操作",
              "actions": [
                {"type":"adjust_words","date":"2026-11-10","newDelta":40,"reviewDelta":80},
                {"type":"retire_recurring_task","name":"晨读"}
              ]
            }
            ```
        """.trimIndent()
        val parsed = AiResponseParser.parse(raw, plan, state, today)
        assertEquals("已整理好操作", parsed.reply)
        assertEquals(2, parsed.actions.size)
        assertTrue(parsed.actions[0].selected)
        assertFalse(parsed.actions[0].destructive)
        assertFalse(parsed.actions[1].selected)
        assertTrue(parsed.actions[1].destructive)

        val plain = AiResponseParser.parse("今天已经完成 2/2 项最低线任务。", plan, state, today)
        assertEquals("今天已经完成 2/2 项最低线任务。", plain.reply)
        assertTrue(plain.actions.isEmpty())

        val invalidChapter = AiResponseParser.parse(
            """{"reply":"x","actions":[{"type":"set_chapter_done","subjectKey":"phys","index":99,"done":true}]}""",
            plan,
            state,
            today,
        )
        assertTrue(invalidChapter.actions.isEmpty())
    }

    @Test
    fun executorAppliesRecordsAndPlanChangesAndIsolatesFailures() {
        val today = "2026-11-10"
        val initial = CheckinCore.emptyState()
        val actions = listOf(
            AiProposedAction(
                type = "set_task_done",
                params = JSONObject().put("date", today).put("taskId", "words").put("done", true),
                summary = "勾选背单词",
            ),
            AiProposedAction(
                type = "adjust_hours",
                params = JSONObject().put("date", today).put("subject", "西综").put("delta", 2.0),
                summary = "西综+2h",
            ),
            AiProposedAction(
                type = "adjust_words",
                params = JSONObject().put("date", today).put("newDelta", 40).put("reviewDelta", 60),
                summary = "单词+40/+60",
            ),
            AiProposedAction(
                type = "update_daily_review",
                params = JSONObject().put("date", today).put("doneText", "看完细胞膜章节"),
                summary = "复盘",
            ),
            AiProposedAction(
                type = "set_chapter_done",
                params = JSONObject().put("subjectKey", "phys").put("index", 0).put("done", true).put("date", today),
                summary = "完成生理第1章",
            ),
            AiProposedAction(
                type = "add_mock_score",
                params = JSONObject().put("date", today).put("name", "一模").put("total", 210)
                    .put("parts", JSONObject().put("phys", 50).put("med", 60)),
                summary = "模考",
            ),
            AiProposedAction(
                type = "select_study_focus",
                params = JSONObject().put("subjectKey", "bioc"),
                summary = "切换主攻生化",
            ),
            AiProposedAction(
                type = "set_exam_date",
                params = JSONObject().put("date", "2027-12-26"),
                summary = "改初试日期",
            ),
            AiProposedAction(
                type = "add_recurring_task",
                params = JSONObject().put("name", "错题复盘").put("fromDate", today),
                summary = "新增固定任务",
            ),
            // Future date must fail without rolling back earlier valid actions.
            AiProposedAction(
                type = "adjust_hours",
                params = JSONObject().put("date", "2026-11-11").put("subject", "英语").put("delta", 1.0),
                summary = "未来日期非法",
            ),
        )

        val result = AiActionExecutor.applyBatch(initial, plan, today, actions, now = 1_000L)
        assertNotNull(result.state)
        assertEquals(9, result.outcomes.count { it.success })
        assertEquals(1, result.outcomes.count { !it.success })

        val normalized = CheckinCore.normalizeState(result.state!!)
        val day = normalized.obj("days").obj(today)
        assertTrue(day.obj("t").optBoolean("words"))
        assertEquals(2.0, day.obj("sh").optDouble("西综"), 0.001)
        assertEquals(2.0, day.optDouble("h"), 0.001)
        assertEquals(40, day.obj("w").optInt("n"))
        assertEquals(60, day.obj("w").optInt("r"))
        assertEquals("看完细胞膜章节", day.obj("rw").optString("g"))
        assertTrue(normalized.obj("ch").arr("phys").optBoolean(0))
        assertEquals(today, normalized.obj("cf").optString("phys"))
        assertEquals(1, normalized.arr("scores").length())
        assertEquals("bioc", plan.focusSubject(today, normalized)?.optString("k"))
        assertEquals("2027-12-26", plan.exam(normalized))
        assertTrue("错题复盘" in normalized.arr("recur").values())
        assertNull(normalized.obj("days").optJSONObject("2026-11-11"))
    }

    @Test
    fun executorRejectsInvalidMockScorePartsAndPreservesExistingUndoCleanup() {
        val today = "2026-11-10"
        val state = CheckinCore.emptyState()
        val badScore = AiProposedAction(
            type = "add_mock_score",
            params = JSONObject().put("date", today).put("name", "错分").put("total", 100)
                .put("parts", JSONObject().put("phys", 60).put("med", 60)),
            summary = "超分",
        )
        val scoreRes = AiActionExecutor.applyBatch(state, plan, today, listOf(badScore))
        assertNull(scoreRes.state)
        assertFalse(scoreRes.outcomes.single().success)

        // Delete custom task should also clear matching _undo entry.
        val withCustom = CheckinCore.emptyState()
        val day = StudyPlan.day().put("c", JSONArray().put(JSONObject().put("n", "临时任务").put("d", true)))
        withCustom.obj("days").put(today, day)
        withCustom.put("_undo", UndoStep("tok", today, "c:临时任务", "临时任务", false, 100L).toJson())
        val del = AiProposedAction(
            type = "delete_custom_task",
            params = JSONObject().put("date", today).put("taskId", "c:临时任务"),
            summary = "删除",
            destructive = true,
        )
        val delRes = AiActionExecutor.applyBatch(withCustom, plan, today, listOf(del))
        assertNotNull(delRes.state)
        assertFalse(delRes.state!!.has("_undo"))
    }

    @Test
    fun chatStoreRoundTripsSeparateFile() {
        val chatFile = File.createTempFile("test_ai_chat", ".json")
        chatFile.delete()
        try {
            val store = AiChatStore(chatFile)
            val msgs = listOf(
                AiChatMessage(role = AiRole.USER, content = "你好"),
                AiChatMessage(
                    role = AiRole.ASSISTANT,
                    content = "你好！",
                    actions = listOf(AiProposedAction(type = "set_exam_date", params = JSONObject().put("date", "2027-12-26"), summary = "改日期")),
                ),
            )
            store.save(msgs)
            val restored = store.load()
            assertEquals(2, restored.size)
            assertEquals("set_exam_date", restored[1].actions.single().type)
        } finally {
            chatFile.delete()
        }
    }

    @Test
    fun contextBuilderProducesCompactSnapshotWithExpectedKeys() {
        val state = CheckinCore.emptyState()
        val prompt = AiContextBuilder.buildSystemPrompt(plan, state, "2026-11-10")
        assertTrue(prompt.contains("\"today\":\"2026-11-10\""))
        assertTrue(prompt.contains("\"subjects\""))
        assertTrue(prompt.contains("\"todayTasks\""))
        assertTrue(prompt.contains("set_word_settings"))
    }

    @Test
    fun weeklyActionsNormalizeToMondayAndAdjustWordsRejectsMalformedInput() {
        val state = CheckinCore.emptyState()
        // 2026-11-11 is Wednesday; its Monday is 2026-11-09.
        val weekAction = AiProposedAction(
            type = "update_week_goal",
            params = JSONObject().put("week", "2026-11-11").put("index", 0).put("text", "完成生理第5章"),
            summary = "更新周目标",
        )
        val badWordsAction = AiProposedAction(
            type = "adjust_words",
            params = JSONObject().put("date", "2026-11-10").put("newDelta", "fifty"),
            summary = "调整单词",
        )
        val result = AiActionExecutor.applyBatch(state, plan, "2026-11-11", listOf(weekAction, badWordsAction))
        assertTrue(result.outcomes[0].success)
        assertFalse(result.outcomes[1].success)
        val weeks = result.state!!.obj("weeks")
        assertNull(weeks.optJSONObject("2026-11-11"))
        assertEquals("完成生理第5章", weeks.obj("2026-11-09").arr("must").optString(0))
    }
}
