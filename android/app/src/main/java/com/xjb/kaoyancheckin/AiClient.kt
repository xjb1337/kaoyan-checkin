package com.xjb.kaoyancheckin

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class AiWireMessage(val role: String, val content: String)

internal interface AiBackend {
    suspend fun chat(config: AiConfig, systemPrompt: String, messages: List<AiWireMessage>): String
    suspend fun fetchModels(config: AiConfig): List<String>
    suspend fun testConnection(config: AiConfig): String
}

internal object AiServices {
    var backendOverride: AiBackend? = null
}

internal class AiException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

internal class OpenAiCompatibleClient(
    private val openConnection: (String) -> HttpURLConnection = { URL(it).openConnection() as HttpURLConnection },
) : AiBackend {

    override suspend fun chat(config: AiConfig, systemPrompt: String, messages: List<AiWireMessage>): String {
        val url = AiUrl.chatCompletionsUrl(config.baseUrl)
        val body = buildChatBody(config.model.trim(), systemPrompt, messages)
        val response = execute(url, config.apiKey.trim(), method = "POST", body = body, readTimeout = 60_000)
        return parseChatContent(response)
    }

    override suspend fun fetchModels(config: AiConfig): List<String> {
        val url = AiUrl.modelsUrl(config.baseUrl)
        val response = execute(url, config.apiKey.trim(), method = "GET", body = null, readTimeout = 20_000)
        return parseModelIds(response)
    }

    override suspend fun testConnection(config: AiConfig): String {
        val url = AiUrl.chatCompletionsUrl(config.baseUrl)
        val body = JSONObject()
            .put("model", config.model.trim())
            .put("temperature", 0)
            .put("max_tokens", 16)
            .put("stream", false)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "Reply OK")))
            .toString()
        val response = execute(url, config.apiKey.trim(), method = "POST", body = body, readTimeout = 25_000)
        val content = parseChatContent(response).trim()
        return if (content.isNotEmpty()) "连接成功（${config.model.trim()}）" else "连接成功，但模型返回为空"
    }

    private suspend fun execute(
        url: String,
        apiKey: String,
        method: String,
        body: String?,
        readTimeout: Int,
    ): String = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { continuation ->
            var connection: HttpURLConnection? = null
            continuation.invokeOnCancellation {
                val toClose = connection
                if (toClose != null) {
                    CoroutineScope(Dispatchers.IO).launch { runCatching { toClose.disconnect() } }
                }
            }
            try {
                val conn = openConnection(url)
                connection = conn
                conn.requestMethod = method
                conn.connectTimeout = 15_000
                conn.readTimeout = readTimeout
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("Accept", "application/json")
                conn.setRequestProperty("User-Agent", "KaoyanCheckin-Android/${BuildConfig.VERSION_NAME}")
                if (apiKey.isNotEmpty()) {
                    conn.setRequestProperty("Authorization", "Bearer $apiKey")
                }
                if (body != null) {
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    val bytes = body.toByteArray(Charsets.UTF_8)
                    conn.setFixedLengthStreamingMode(bytes.size)
                    conn.outputStream.use { it.write(bytes) }
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                    val sb = StringBuilder()
                    val buf = CharArray(4096)
                    while (true) {
                        val n = reader.read(buf)
                        if (n < 0) break
                        sb.append(buf, 0, n)
                        if (sb.length > MAX_RESPONSE_CHARS) throw AiException("响应内容过长")
                    }
                    sb.toString()
                }.orEmpty()
                if (code !in 200..299) {
                    throw AiException(formatHttpError(code, text))
                }
                if (continuation.isActive) continuation.resume(text)
            } catch (e: AiException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            } catch (e: SocketTimeoutException) {
                if (continuation.isActive) continuation.resumeWithException(AiException("请求超时，请检查网络或服务响应", e))
            } catch (e: UnknownHostException) {
                if (continuation.isActive) continuation.resumeWithException(AiException("无法解析域名，请检查 Base URL", e))
            } catch (e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(AiException("网络错误：${e.message ?: "连接失败"}", e))
            } catch (e: Exception) {
                if (continuation.isActive) continuation.resumeWithException(AiException(e.message ?: "请求失败", e))
            } finally {
                runCatching { connection?.disconnect() }
            }
        }
    }

    companion object {
        private const val MAX_RESPONSE_CHARS = 1_048_576

        internal fun buildChatBody(model: String, systemPrompt: String, messages: List<AiWireMessage>): String {
            val arr = JSONArray()
            arr.put(JSONObject().put("role", "system").put("content", systemPrompt))
            messages.forEach { msg ->
                arr.put(JSONObject().put("role", msg.role).put("content", msg.content))
            }
            return JSONObject()
                .put("model", model)
                .put("temperature", 0.2)
                .put("stream", false)
                .put("messages", arr)
                .toString()
        }

        internal fun parseChatContent(raw: String): String {
            val json = runCatching { JSONObject(raw) }.getOrNull()
                ?: throw AiException("服务返回的不是有效 JSON")
            json.optJSONObject("error")?.let { err ->
                val msg = err.optString("message").ifBlank { err.toString() }
                throw AiException("接口错误：$msg")
            }
            val choices = json.optJSONArray("choices")
                ?: throw AiException("响应缺少 choices 字段")
            if (choices.length() == 0) throw AiException("响应 choices 为空")
            val message = choices.optJSONObject(0)?.optJSONObject("message")
                ?: throw AiException("响应缺少 message 字段")
            val content = message.opt("content")
            return when (content) {
                is String -> content
                is JSONArray -> (0 until content.length())
                    .mapNotNull { content.optJSONObject(it)?.optString("text")?.takeIf(String::isNotEmpty) }
                    .joinToString("\n")
                else -> throw AiException("响应 content 为空")
            }
        }

        internal fun parseModelIds(raw: String): List<String> {
            val json = runCatching { JSONObject(raw) }.getOrNull()
                ?: throw AiException("模型列表不是有效 JSON")
            json.optJSONObject("error")?.let { err ->
                val msg = err.optString("message").ifBlank { err.toString() }
                throw AiException("获取模型失败：$msg")
            }
            val data = json.optJSONArray("data") ?: return emptyList()
            return (0 until data.length())
                .mapNotNull { data.optJSONObject(it)?.optString("id")?.takeIf(String::isNotBlank) }
                .distinct()
                .sorted()
        }

        internal fun formatHttpError(code: Int, body: String): String {
            val detail = runCatching {
                JSONObject(body).optJSONObject("error")?.optString("message")
            }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: body.trim().take(160).takeIf { it.isNotBlank() }
            val hint = when (code) {
                401 -> "API Key 无效或未授权"
                403 -> "无权限访问该接口"
                404 -> "地址不存在，请检查 Base URL（通常需含 /v1）"
                429 -> "请求过于频繁或额度不足"
                else -> "HTTP $code"
            }
            return if (detail != null) "$hint：$detail" else hint
        }
    }
}
