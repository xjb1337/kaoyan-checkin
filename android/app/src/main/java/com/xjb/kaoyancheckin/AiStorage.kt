package com.xjb.kaoyancheckin

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** User-configured OpenAI-compatible API endpoint, kept separate from study data & backups. */
internal data class AiConfig(
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
) {
    val isConfigured: Boolean
        get() = AiUrl.normalizeBaseUrl(baseUrl) != null && apiKey.isNotBlank() && model.isNotBlank()

    val isCleartextHttp: Boolean
        get() = AiUrl.isCleartextHttp(baseUrl)
}

internal object AiUrl {
    fun normalizeBaseUrl(raw: String): String? {
        var trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return null
        if (!trimmed.startsWith("https://", ignoreCase = true) && !trimmed.startsWith("http://", ignoreCase = true)) {
            return null
        }
        val lower = trimmed.lowercase()
        when {
            lower.endsWith("/chat/completions") -> trimmed = trimmed.dropLast("/chat/completions".length)
            lower.endsWith("/completions") -> trimmed = trimmed.dropLast("/completions".length)
            lower.endsWith("/models") -> trimmed = trimmed.dropLast("/models".length)
        }
        return trimmed.trimEnd('/').takeIf { it.contains("://") && it.substringAfter("://").isNotBlank() }
    }

    fun chatCompletionsUrl(baseUrl: String): String {
        val base = normalizeBaseUrl(baseUrl) ?: throw IllegalArgumentException("Base URL 无效，需以 http:// 或 https:// 开头")
        return "$base/chat/completions"
    }

    fun modelsUrl(baseUrl: String): String {
        val base = normalizeBaseUrl(baseUrl) ?: throw IllegalArgumentException("Base URL 无效，需以 http:// 或 https:// 开头")
        return "$base/models"
    }

    fun isCleartextHttp(baseUrl: String): Boolean = baseUrl.trim().startsWith("http://", ignoreCase = true)
}

internal interface SecretCipher {
    fun encrypt(plain: String): String
    fun decrypt(encoded: String): String?
}

internal object KeystoreSecretCipher : SecretCipher {
    private const val PROVIDER = "AndroidKeyStore"
    private const val ALIAS = "kaoyan_ai_api_key_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_LENGTH = 12
    private const val TAG_BITS = 128

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    override fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        val bytes = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + bytes.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(bytes, 0, combined, iv.size, bytes.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    override fun decrypt(encoded: String): String? {
        if (encoded.isEmpty()) return ""
        return runCatching {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size <= IV_LENGTH) return null
            val iv = combined.copyOfRange(0, IV_LENGTH)
            val data = combined.copyOfRange(IV_LENGTH, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(data), Charsets.UTF_8)
        }.getOrNull()
    }
}

/** Stored in its own SharedPreferences, deliberately outside checkin.db and JSON backups. */
internal class AiConfigRepository(
    context: Context,
    private val cipher: SecretCipher = KeystoreSecretCipher,
) {
    private val preferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    fun load(): AiConfig {
        val baseUrl = preferences.getString(KEY_BASE_URL, "").orEmpty()
        val model = preferences.getString(KEY_MODEL, "").orEmpty()
        val encrypted = preferences.getString(KEY_API_KEY_ENC, "").orEmpty()
        val apiKey = if (encrypted.isEmpty()) "" else cipher.decrypt(encrypted).orEmpty()
        return AiConfig(baseUrl = baseUrl, apiKey = apiKey, model = model)
    }

    fun save(config: AiConfig) {
        val encrypted = if (config.apiKey.isBlank()) "" else cipher.encrypt(config.apiKey.trim())
        preferences.edit()
            .putString(KEY_BASE_URL, config.baseUrl.trim())
            .putString(KEY_MODEL, config.model.trim())
            .putString(KEY_API_KEY_ENC, encrypted)
            .apply()
    }

    fun clear() {
        preferences.edit().clear().apply()
    }

    companion object {
        internal const val PREFERENCES = "ai_assistant"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_MODEL = "model"
        private const val KEY_API_KEY_ENC = "api_key_enc"
    }
}

internal enum class AiRole { USER, ASSISTANT }

internal enum class AiActionStatus { PENDING, APPLIED, FAILED, SKIPPED }

internal data class AiProposedAction(
    val id: String = UUID.randomUUID().toString(),
    val type: String,
    val params: JSONObject,
    val summary: String,
    val detail: String = "",
    val targetDate: String? = null,
    val destructive: Boolean = false,
    val selected: Boolean = !destructive,
    val status: AiActionStatus = AiActionStatus.PENDING,
    val resultMessage: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("type", type)
        .put("params", params)
        .put("summary", summary)
        .put("detail", detail)
        .put("targetDate", targetDate ?: JSONObject.NULL)
        .put("destructive", destructive)
        .put("selected", selected)
        .put("status", status.name)
        .put("resultMessage", resultMessage)

    companion object {
        fun fromJson(json: JSONObject): AiProposedAction? = runCatching {
            val type = json.optString("type").takeIf { it.isNotEmpty() } ?: return null
            val params = json.optJSONObject("params") ?: JSONObject()
            val status = runCatching { AiActionStatus.valueOf(json.optString("status")) }.getOrDefault(AiActionStatus.PENDING)
            val destructive = json.optBoolean("destructive", false)
            AiProposedAction(
                id = json.optString("id").ifEmpty { UUID.randomUUID().toString() },
                type = type,
                params = params,
                summary = json.optString("summary", type),
                detail = json.optString("detail", ""),
                targetDate = json.optString("targetDate", "").takeIf { it.isNotEmpty() && it != "null" },
                destructive = destructive,
                selected = json.optBoolean("selected", !destructive),
                status = status,
                resultMessage = json.optString("resultMessage", ""),
            )
        }.getOrNull()
    }
}

internal data class AiChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: AiRole,
    val content: String,
    val timestamp: Long = System.currentTimeMillis(),
    val actions: List<AiProposedAction> = emptyList(),
    val error: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("role", role.name)
        .put("content", content)
        .put("timestamp", timestamp)
        .put("error", error)
        .put("actions", JSONArray().apply { actions.forEach { put(it.toJson()) } })

    companion object {
        fun fromJson(json: JSONObject): AiChatMessage? = runCatching {
            val role = runCatching { AiRole.valueOf(json.optString("role")) }.getOrNull() ?: return null
            val actions = json.optJSONArray("actions")?.let { arr ->
                (0 until arr.length()).mapNotNull { AiProposedAction.fromJson(arr.optJSONObject(it) ?: return@mapNotNull null) }
            }.orEmpty()
            AiChatMessage(
                id = json.optString("id").ifEmpty { UUID.randomUUID().toString() },
                role = role,
                content = json.optString("content", ""),
                timestamp = json.optLong("timestamp", 0L),
                actions = actions,
                error = json.optBoolean("error", false),
            )
        }.getOrNull()
    }
}

/** Separate local chat history file; never written into checkin.db or exported backups. */
internal class AiChatStore(private val file: File) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, FILE_NAME))

    fun load(): List<AiChatMessage> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val raw = file.readText(Charsets.UTF_8)
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { idx ->
                arr.optJSONObject(idx)?.let(AiChatMessage::fromJson)
            }.takeLast(MAX_MESSAGES)
        }.getOrDefault(emptyList())
    }

    fun save(messages: List<AiChatMessage>) {
        val trimmed = messages.takeLast(MAX_MESSAGES)
        val arr = JSONArray()
        trimmed.forEach { arr.put(it.toJson()) }
        runCatching {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(arr.toString(), Charsets.UTF_8)
            if (!temp.renameTo(file)) {
                file.writeText(arr.toString(), Charsets.UTF_8)
                temp.delete()
            }
        }
    }

    fun clear() {
        runCatching { if (file.exists()) file.delete() }
    }

    companion object {
        internal const val FILE_NAME = "ai_chat_history.json"
        internal const val MAX_MESSAGES = 60
    }
}
