package com.xjb.kaoyancheckin

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xjb.kaoyancheckin.ui.theme.webColors

@Composable
internal fun AiSettingsSection(
    ai: AiViewModel,
    notify: (String) -> Unit,
) {
    val c = webColors
    var baseUrl by rememberSaveable(ai.config.baseUrl) { mutableStateOf(ai.config.baseUrl) }
    var apiKey by rememberSaveable(ai.config.apiKey) { mutableStateOf(ai.config.apiKey) }
    var model by rememberSaveable(ai.config.model) { mutableStateOf(ai.config.model) }
    var revealKey by rememberSaveable { mutableStateOf(false) }
    var modelsMenuOpen by remember { mutableStateOf(false) }
    var pendingModelsMenu by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val hasUnsavedChanges = baseUrl.trim() != ai.config.baseUrl ||
        apiKey.trim() != ai.config.apiKey ||
        model.trim() != ai.config.model

    LaunchedEffect(ai.isLoadingModels, ai.availableModels) {
        if (!ai.isLoadingModels && pendingModelsMenu) {
            pendingModelsMenu = false
            if (ai.availableModels.isNotEmpty()) modelsMenuOpen = true
        }
    }

    val badgeText = when {
        hasUnsavedChanges -> "未保存"
        ai.config.isConfigured && ai.config.isCleartextHttp -> "HTTP 明文"
        ai.config.isConfigured -> "已配置"
        else -> "未配置"
    }
    val badgeColor = when {
        hasUnsavedChanges -> c.orange
        ai.config.isConfigured && ai.config.isCleartextHttp -> c.orange
        ai.config.isConfigured -> c.green
        else -> c.sub
    }
    val badgeBg = when {
        hasUnsavedChanges -> c.chipOrange
        ai.config.isConfigured && ai.config.isCleartextHttp -> c.chipOrange
        ai.config.isConfigured -> c.chipGreen
        else -> c.bg
    }

    Section("AI 助手", badge = badgeText, badgeColor = badgeColor, badgeBackground = badgeBg) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AiTextField(
                label = "Base URL",
                value = baseUrl,
                onValueChange = { baseUrl = it },
                placeholder = "https://api.openai.com/v1",
                keyboardType = KeyboardType.Uri,
            )
            if (AiUrl.isCleartextHttp(baseUrl)) {
                Text("HTTP 为明文传输，仅建议用于局域网或本地模型", color = c.orange, fontSize = 12.sp)
            }
            AiTextField(
                label = "API Key",
                value = apiKey,
                onValueChange = { apiKey = it },
                placeholder = "sk-...",
                password = !revealKey,
                trailing = {
                    Text(
                        if (revealKey) "隐藏" else "显示",
                        color = c.accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clip(RoundedCornerShape(6.dp))
                            .clickable(role = Role.Button) { revealKey = !revealKey }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                },
            )
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.weight(1f)) {
                    AiTextField(
                        label = "Model",
                        value = model,
                        onValueChange = { model = it },
                        placeholder = "gpt-4o-mini / deepseek-chat",
                    )
                }
                Box {
                    WebButton(
                        if (ai.isLoadingModels) "拉取中" else "拉取模型",
                        {
                            pendingModelsMenu = true
                            ai.fetchModels(baseUrl, apiKey)
                        },
                        enabled = !ai.isLoadingModels && baseUrl.isNotBlank(),
                    )
                    DropdownMenu(
                        expanded = modelsMenuOpen && ai.availableModels.isNotEmpty(),
                        onDismissRequest = { modelsMenuOpen = false },
                    ) {
                        ai.availableModels.take(60).forEach { id ->
                            DropdownMenuItem(
                                text = { Text(id, fontSize = 13.sp) },
                                onClick = {
                                    model = id
                                    modelsMenuOpen = false
                                },
                            )
                        }
                    }
                }
            }
            if (ai.modelError.isNotEmpty()) {
                Text(ai.modelError, color = c.red, fontSize = 12.sp)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WebButton(
                    if (ai.isTesting) "测试中…" else "测试连接",
                    { ai.testConnection(baseUrl, apiKey, model) },
                    Modifier.weight(1f),
                    enabled = !ai.isTesting,
                )
                WebButton(
                    "保存配置",
                    {
                        val err = ai.saveConfig(baseUrl, apiKey, model)
                        if (err != null) notify(err) else notify("AI 配置已保存（仅存本机）")
                    },
                    Modifier.weight(1f),
                    primary = true,
                )
            }
            ai.testStatus?.let { (ok, msg) ->
                Text(msg, color = if (ok) c.green else c.red, fontSize = 12.sp)
            }
            if (ai.config.baseUrl.isNotEmpty() || ai.config.apiKey.isNotEmpty() || ai.config.model.isNotEmpty()) {
                WebButton("清除配置", { confirmClear = true }, Modifier.fillMaxWidth(), danger = true)
            }
        }
    }

    if (confirmClear) {
        ConfirmDialog(
            "清除 AI 配置？",
            "将移除本机保存的 Base URL、API Key 与 Model。",
            { confirmClear = false },
        ) {
            ai.clearConfig()
            baseUrl = ""
            apiKey = ""
            model = ""
            notify("已清除 AI 配置")
        }
    }
}

@Composable
private fun AiTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    password: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = webColors
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = c.sub, fontSize = 12.sp)
        Row(
            Modifier.fillMaxWidth().defaultMinSize(minHeight = 44.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(c.bg)
                .border(1.dp, c.line, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) {
                    Text(placeholder, color = c.sub.copy(alpha = .7f), fontSize = 13.sp)
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = c.text, fontSize = 13.sp),
                    cursorBrush = SolidColor(c.accent),
                    visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            trailing?.invoke()
        }
    }
}
