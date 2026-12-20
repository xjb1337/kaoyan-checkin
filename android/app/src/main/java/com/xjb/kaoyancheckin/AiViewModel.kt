package com.xjb.kaoyancheckin

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal class AiViewModel(
    app: Application,
    private val configRepository: AiConfigRepository = AiConfigRepository(app),
    private val chatStore: AiChatStore = AiChatStore(app),
    private val backendProvider: () -> AiBackend = { AiServices.backendOverride ?: OpenAiCompatibleClient() },
) : AndroidViewModel(app) {
    var config by mutableStateOf(configRepository.load())
        private set
    var messages by mutableStateOf(chatStore.load())
        private set
    var sheetOpen by mutableStateOf(false)
        private set
    var isSending by mutableStateOf(false)
        private set
    var isApplying by mutableStateOf(false)
        private set
    var isTesting by mutableStateOf(false)
        private set
    var testStatus by mutableStateOf<Pair<Boolean, String>?>(null)
        private set
    var isLoadingModels by mutableStateOf(false)
        private set
    var availableModels by mutableStateOf<List<String>>(emptyList())
        private set
    var modelError by mutableStateOf("")
        private set

    private var sendJob: Job? = null
    private var chatGeneration = 0L
    private var cleared = false
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val storeDispatcher = Dispatchers.IO.limitedParallelism(1)

    fun openSheet() { sheetOpen = true }
    fun closeSheet() { sheetOpen = false }

    fun saveConfig(baseUrl: String, apiKey: String, model: String): String? {
        val trimmedUrl = baseUrl.trim()
        val trimmedKey = apiKey.trim()
        val trimmedModel = model.trim()
        if (trimmedUrl.isNotEmpty() && AiUrl.normalizeBaseUrl(trimmedUrl) == null) {
            return "Base URL 须以 http:// 或 https:// 开头"
        }
        val next = AiConfig(baseUrl = trimmedUrl, apiKey = trimmedKey, model = trimmedModel)
        runCatching { configRepository.save(next) }
            .onFailure { return "保存失败：${it.message}" }
        config = next
        testStatus = null
        modelError = ""
        return null
    }

    fun clearConfig() {
        runCatching { configRepository.clear() }
        config = AiConfig()
        availableModels = emptyList()
        testStatus = null
        modelError = ""
    }

    fun fetchModels(baseUrl: String, apiKey: String) {
        if (isLoadingModels) return
        val normalized = AiUrl.normalizeBaseUrl(baseUrl)
        if (normalized == null) {
            modelError = "请先填写有效的 Base URL"
            return
        }
        isLoadingModels = true
        modelError = ""
        viewModelScope.launch {
            try {
                val list = backendProvider().fetchModels(AiConfig(baseUrl = normalized, apiKey = apiKey.trim(), model = ""))
                availableModels = list
                if (list.isEmpty()) modelError = "未返回可用模型"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                modelError = e.message ?: "获取模型失败"
            } finally {
                isLoadingModels = false
            }
        }
    }

    fun testConnection(baseUrl: String, apiKey: String, model: String) {
        if (isTesting) return
        val normalized = AiUrl.normalizeBaseUrl(baseUrl)
        if (normalized == null) {
            testStatus = false to "Base URL 须以 http:// 或 https:// 开头"
            return
        }
        if (model.isBlank()) {
            testStatus = false to "请先填写或选择 Model"
            return
        }
        isTesting = true
        testStatus = null
        viewModelScope.launch {
            try {
                val result = backendProvider().testConnection(
                    AiConfig(baseUrl = normalized, apiKey = apiKey.trim(), model = model.trim()),
                )
                testStatus = true to result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                testStatus = false to (e.message ?: "连接失败")
            } finally {
                isTesting = false
            }
        }
    }

    fun send(rawText: String, checkinModel: CheckinViewModel) {
        val text = rawText.trim()
        if (text.isEmpty() || isSending) return
        if (!config.isConfigured) {
            appendMessage(AiChatMessage(role = AiRole.ASSISTANT, content = "尚未配置 AI 接口，请先前往设置填写 Base URL、API Key 与 Model。", error = true))
            return
        }
        val userMessage = AiChatMessage(role = AiRole.USER, content = text)
        appendMessage(userMessage)
        isSending = true
        val historySnapshot = messages
            .filter { !it.error }
            .takeLast(MAX_WIRE_HISTORY)
            .map { msg ->
                val content = if (msg.role == AiRole.ASSISTANT && msg.actions.isNotEmpty()) {
                    val summary = msg.actions.joinToString("；") { "${it.summary}(${it.status.name})" }
                    "${msg.content}\n[已生成的预览操作：$summary]"
                } else msg.content
                AiWireMessage(if (msg.role == AiRole.USER) "user" else "assistant", content)
            }
        val plan = checkinModel.plan
        val stateSnapshot = checkinModel.state
        val today = checkinModel.currentDay()
        val activeConfig = config

        val generation = chatGeneration
        sendJob = viewModelScope.launch {
            try {
                val systemPrompt = withContext(Dispatchers.Default) {
                    AiContextBuilder.buildSystemPrompt(plan, stateSnapshot, today)
                }
                val rawReply = backendProvider().chat(activeConfig, systemPrompt, historySnapshot)
                val parsed = withContext(Dispatchers.Default) {
                    AiResponseParser.parse(rawReply, plan, stateSnapshot, today)
                }
                if (!cleared && generation == chatGeneration) {
                    appendMessage(
                        AiChatMessage(
                            role = AiRole.ASSISTANT,
                            content = parsed.reply,
                            actions = parsed.actions,
                        ),
                    )
                }
            } catch (e: CancellationException) {
                if (!cleared && generation == chatGeneration) {
                    appendMessage(AiChatMessage(role = AiRole.ASSISTANT, content = "已取消请求。", error = true))
                }
                throw e
            } catch (e: Exception) {
                if (!cleared && generation == chatGeneration) {
                    appendMessage(AiChatMessage(role = AiRole.ASSISTANT, content = e.message ?: "请求失败", error = true))
                }
            } finally {
                isSending = false
                sendJob = null
            }
        }
    }

    fun cancelSend() {
        sendJob?.cancel()
    }

    fun toggleActionSelected(messageId: String, actionId: String) {
        updateMessage(messageId) { msg ->
            msg.copy(actions = msg.actions.map { action ->
                if (action.id == actionId && action.status == AiActionStatus.PENDING) {
                    action.copy(selected = !action.selected)
                } else action
            })
        }
    }

    fun setAllPendingActionsSelected(messageId: String, selected: Boolean) {
        updateMessage(messageId) { msg ->
            msg.copy(actions = msg.actions.map { action ->
                if (action.status == AiActionStatus.PENDING) action.copy(selected = selected) else action
            })
        }
    }

    fun skipPendingActions(messageId: String) {
        updateMessage(messageId) { msg ->
            msg.copy(actions = msg.actions.map { action ->
                if (action.status == AiActionStatus.PENDING) {
                    action.copy(status = AiActionStatus.SKIPPED, selected = false, resultMessage = "已跳过")
                } else action
            })
        }
    }

    fun applySelectedActions(messageId: String, checkinModel: CheckinViewModel) {
        if (isApplying) return
        val message = messages.firstOrNull { it.id == messageId } ?: return
        val toApply = message.actions.filter { it.status == AiActionStatus.PENDING && it.selected }
        if (toApply.isEmpty()) return
        isApplying = true
        viewModelScope.launch {
            try {
                val outcomes = checkinModel.applyAiActions(toApply)
                val byId = outcomes.associateBy { it.id }
                var okCount = 0
                var failCount = 0
                updateMessage(messageId) { msg ->
                    msg.copy(actions = msg.actions.map { action ->
                        val outcome = byId[action.id] ?: return@map action
                        if (outcome.success) okCount++ else failCount++
                        action.copy(
                            status = if (outcome.success) AiActionStatus.APPLIED else AiActionStatus.FAILED,
                            selected = false,
                            resultMessage = outcome.message,
                        )
                    })
                }
                when {
                    failCount == 0 -> checkinModel.notify("已执行 $okCount 项操作")
                    okCount == 0 -> checkinModel.notify("$failCount 项操作执行失败")
                    else -> checkinModel.notify("已执行 $okCount 项，失败 $failCount 项")
                }
            } finally {
                isApplying = false
            }
        }
    }

    fun clearChat() {
        chatGeneration++
        cancelSend()
        messages = emptyList()
        viewModelScope.launch(storeDispatcher) { runCatching { chatStore.clear() } }
    }

    private fun appendMessage(message: AiChatMessage) {
        val next = (messages + message).takeLast(AiChatStore.MAX_MESSAGES)
        messages = next
        viewModelScope.launch(storeDispatcher) { runCatching { chatStore.save(next) } }
    }

    private fun updateMessage(messageId: String, transform: (AiChatMessage) -> AiChatMessage) {
        val next = messages.map { if (it.id == messageId) transform(it) else it }
        messages = next
        viewModelScope.launch(storeDispatcher) { runCatching { chatStore.save(next) } }
    }

    override fun onCleared() {
        cleared = true
        sendJob?.cancel()
        super.onCleared()
    }

    companion object {
        private const val MAX_WIRE_HISTORY = 12

        fun factory(app: Application): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(AiViewModel::class.java))
                @Suppress("UNCHECKED_CAST")
                return AiViewModel(app) as T
            }
        }
    }
}
