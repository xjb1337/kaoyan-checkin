package com.xjb.kaoyancheckin

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xjb.kaoyancheckin.ui.theme.webColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AiChatSheet(
    ai: AiViewModel,
    checkin: CheckinViewModel,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = webColors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var input by rememberSaveable { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val messages = ai.messages

    LaunchedEffect(messages.size, ai.isSending) {
        val target = (messages.size + if (ai.isSending) 1 else 0) - 1
        if (target >= 0) listState.animateScrollToItem(target)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.bg,
        contentColor = c.text,
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        Column(
            Modifier.fillMaxWidth().fillMaxHeight(0.92f)
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Row(
                Modifier.fillMaxWidth().background(c.card)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("AI 助手", style = MaterialTheme.typography.titleLarge, color = c.text)
                    if (ai.config.isConfigured) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                ai.config.model,
                                color = c.sub,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (ai.config.isCleartextHttp) {
                                Chip("HTTP 明文", c.orange, c.chipOrange)
                            }
                        }
                    }
                }
                if (messages.isNotEmpty()) {
                    WebButton("清空", { confirmClear = true })
                }
                WebButton("设置", {
                    onDismiss()
                    onOpenSettings()
                })
                Box(
                    Modifier.defaultMinSize(minWidth = 40.dp, minHeight = 40.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onDismiss)
                        .semantics { contentDescription = "关闭 AI 助手" },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("✕", color = c.sub, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Divider()

            if (!ai.config.isConfigured) {
                Box(Modifier.weight(1f).fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                    Section("未配置接口") {
                        Text("填写 OpenAI 兼容的 Base URL、API Key 与 Model", color = c.sub, fontSize = 13.sp)
                        Spacer(Modifier.height(12.dp))
                        WebButton("前往设置", {
                            onDismiss()
                            onOpenSettings()
                        }, Modifier.fillMaxWidth(), big = true, primary = true)
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (messages.isEmpty()) {
                        item(key = "empty-prompts") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                QuickPromptChip("帮我看看今天还差什么没做") { ai.send(it, checkin) }
                                QuickPromptChip("今天背了40个新词，复习80个，学了2小时西综") { ai.send(it, checkin) }
                                QuickPromptChip("把本周目标1设为完成生理第5章") { ai.send(it, checkin) }
                                QuickPromptChip("统计近一周总时长和单词量") { ai.send(it, checkin) }
                            }
                        }
                    }
                    items(messages, key = { it.id }) { msg ->
                        MessageItem(
                            message = msg,
                            applying = ai.isApplying,
                            onToggleAction = { actionId -> ai.toggleActionSelected(msg.id, actionId) },
                            onToggleAll = { selected -> ai.setAllPendingActionsSelected(msg.id, selected) },
                            onApply = { ai.applySelectedActions(msg.id, checkin) },
                            onSkip = { ai.skipPendingActions(msg.id) },
                        )
                    }
                    if (ai.isSending) {
                        item(key = "sending") {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Start,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    Modifier.clip(RoundedCornerShape(14.dp))
                                        .background(c.card)
                                        .border(1.dp, c.line, RoundedCornerShape(14.dp))
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = c.accent)
                                    Text("思考中…", color = c.sub, fontSize = 13.sp)
                                }
                            }
                        }
                    }
                }
            }

            Divider()
            Row(
                Modifier.fillMaxWidth().background(c.card).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier.weight(1f).heightIn(min = 44.dp, max = 120.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.bg)
                        .border(1.dp, c.line, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (input.isEmpty()) {
                        Text("说一句话记录或改计划…", color = c.sub, fontSize = 14.sp)
                    }
                    BasicTextField(
                        value = input,
                        onValueChange = { input = it },
                        enabled = ai.config.isConfigured && !ai.isSending,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.text),
                        cursorBrush = SolidColor(c.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = {
                            if (input.isNotBlank() && !ai.isSending && ai.config.isConfigured) {
                                val text = input
                                input = ""
                                ai.send(text, checkin)
                            }
                        }),
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 4,
                    )
                }
                if (ai.isSending) {
                    WebButton("取消", { ai.cancelSend() }, danger = true)
                } else {
                    WebButton(
                        "发送",
                        {
                            val text = input
                            input = ""
                            ai.send(text, checkin)
                        },
                        enabled = ai.config.isConfigured && input.isNotBlank(),
                        primary = true,
                    )
                }
            }
        }
    }

    if (confirmClear) {
        ConfirmDialog(
            "清空 AI 对话记录？",
            "只清空本机对话记录，不影响学习打卡数据。",
            { confirmClear = false },
        ) { ai.clearChat() }
    }
}

@Composable
private fun QuickPromptChip(text: String, onClick: (String) -> Unit) {
    val c = webColors
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(c.card)
            .border(1.dp, c.line, RoundedCornerShape(12.dp))
            .clickable(role = Role.Button) { onClick(text) }
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(text, color = c.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text("↗", color = c.accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

/** Lightweight inline markdown renderer for **bold** and `code` spans in assistant messages. */
private fun formatSimpleMarkdown(raw: String, codeBg: Color, codeFg: Color): AnnotatedString = buildAnnotatedString {
    var i = 0
    val n = raw.length
    while (i < n) {
        when {
            i + 1 < n && raw[i] == '*' && raw[i + 1] == '*' -> {
                val end = raw.indexOf("**", i + 2)
                if (end > i + 2) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(raw.substring(i + 2, end)) }
                    i = end + 2
                } else {
                    append(raw[i++])
                }
            }
            raw[i] == '`' -> {
                val end = raw.indexOf('`', i + 1)
                if (end > i + 1) {
                    withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg, color = codeFg)) {
                        append(" ${raw.substring(i + 1, end)} ")
                    }
                    i = end + 1
                } else {
                    append(raw[i++])
                }
            }
            else -> append(raw[i++])
        }
    }
}

@Composable
private fun MessageItem(
    message: AiChatMessage,
    applying: Boolean,
    onToggleAction: (String) -> Unit,
    onToggleAll: (Boolean) -> Unit,
    onApply: () -> Unit,
    onSkip: () -> Unit,
) {
    val c = webColors
    if (message.role == AiRole.USER) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Text(
                message.content,
                color = Color.White,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                modifier = Modifier.widthIn(max = 300.dp)
                    .clip(RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp))
                    .background(c.blue)
                    .padding(horizontal = 12.dp, vertical = 9.dp),
            )
        }
    } else {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val bubbleBg = if (message.error) Color(0xFFEF4444).copy(alpha = .10f) else c.card
            val bubbleBorder = if (message.error) c.red.copy(alpha = .4f) else c.line
            val formatted = remember(message.content, message.error, c.bg, c.accent) {
                if (message.error) AnnotatedString(message.content)
                else formatSimpleMarkdown(message.content, c.bg, c.accent)
            }
            Text(
                formatted,
                color = if (message.error) c.red else c.text,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                modifier = Modifier.widthIn(max = 340.dp)
                    .clip(RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp))
                    .background(bubbleBg)
                    .border(1.dp, bubbleBorder, RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
            )
            if (message.actions.isNotEmpty()) {
                ActionPreviewCard(
                    actions = message.actions,
                    applying = applying,
                    onToggle = onToggleAction,
                    onToggleAll = onToggleAll,
                    onApply = onApply,
                    onSkip = onSkip,
                )
            }
        }
    }
}

@Composable
private fun ActionPreviewCard(
    actions: List<AiProposedAction>,
    applying: Boolean,
    onToggle: (String) -> Unit,
    onToggleAll: (Boolean) -> Unit,
    onApply: () -> Unit,
    onSkip: () -> Unit,
) {
    val c = webColors
    val pending = actions.filter { it.status == AiActionStatus.PENDING }
    val selectedCount = pending.count { it.selected }
    val allSelected = pending.isNotEmpty() && selectedCount == pending.size
    val hasDestructiveSelected = pending.any { it.selected && it.destructive }

    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.card)
            .border(1.dp, c.line, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("操作预览", color = c.sub, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            if (pending.size >= 2 && !applying) {
                Text(
                    if (allSelected) "取消全选" else "全选",
                    color = c.accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp))
                        .clickable(role = Role.Button) { onToggleAll(!allSelected) }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
            when {
                pending.isNotEmpty() -> Chip("待确认 ${pending.size}", c.accent, c.chipBlue)
                actions.any { it.status == AiActionStatus.FAILED } -> Chip("部分失败", c.red, Color(0xFFEF4444).copy(alpha = .12f))
                actions.all { it.status == AiActionStatus.SKIPPED } -> Chip("已跳过", c.sub, c.bg)
                else -> Chip("已完成", c.green, c.chipGreen)
            }
        }
        actions.forEach { action ->
            val canToggle = action.status == AiActionStatus.PENDING && !applying
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(c.bg)
                    .border(
                        1.dp,
                        if (action.destructive && action.selected && action.status == AiActionStatus.PENDING) c.red.copy(alpha = .5f) else c.line,
                        RoundedCornerShape(10.dp),
                    )
                    .clickable(enabled = canToggle, role = Role.Checkbox) { onToggle(action.id) }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.padding(top = 2.dp)) {
                    RoundCheck(
                        checked = when (action.status) {
                            AiActionStatus.PENDING -> action.selected
                            AiActionStatus.APPLIED -> true
                            AiActionStatus.FAILED, AiActionStatus.SKIPPED -> false
                        },
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            action.summary,
                            color = c.text,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (action.destructive) {
                            Chip("危险", c.red, Color(0xFFEF4444).copy(alpha = .12f))
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        action.targetDate?.let { date ->
                            Chip(date, c.sub, c.card)
                        }
                        when (action.status) {
                            AiActionStatus.APPLIED -> Chip("已执行", c.green, c.chipGreen)
                            AiActionStatus.SKIPPED -> Chip("已跳过", c.sub, c.card)
                            AiActionStatus.FAILED -> Chip("失败", c.red, Color(0xFFEF4444).copy(alpha = .12f))
                            AiActionStatus.PENDING -> Unit
                        }
                    }
                    if (action.detail.isNotEmpty()) {
                        Text(action.detail, color = c.sub, fontSize = 12.sp, lineHeight = 17.sp)
                    }
                    if (action.status == AiActionStatus.FAILED && action.resultMessage.isNotEmpty()) {
                        Text(action.resultMessage, color = c.red, fontSize = 12.sp)
                    }
                }
            }
        }
        if (pending.isNotEmpty()) {
            if (hasDestructiveSelected) {
                Text("已勾选删除/停用操作，请确认无误", color = c.red, fontSize = 12.sp)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WebButton("跳过", onSkip, Modifier.weight(1f), enabled = !applying)
                WebButton(
                    if (applying) "执行中…" else "确认执行 ($selectedCount)",
                    onApply,
                    Modifier.weight(1.6f),
                    enabled = !applying && selectedCount > 0,
                    primary = !hasDestructiveSelected,
                    danger = hasDestructiveSelected,
                )
            }
        }
    }
}
