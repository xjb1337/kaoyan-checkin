package com.xjb.kaoyancheckin

import android.Manifest
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.xjb.kaoyancheckin.ui.theme.AppTheme
import com.xjb.kaoyancheckin.ui.theme.WebColors
import com.xjb.kaoyancheckin.ui.theme.paletteFor
import com.xjb.kaoyancheckin.ui.theme.webColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate

// Web vSet: exam, recurring tasks, makeup cards, backup/recovery and danger controls.
@Composable
internal fun SettingsScreen(
    model: CheckinViewModel,
    updates: UpdateViewModel,
    appearance: ThemeViewModel,
    reminder: ReminderViewModel,
    ai: AiViewModel,
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var pasted by rememberSaveable { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var retireTarget by remember { mutableStateOf<String?>(null) }
    val prefs = remember(context) { context.getSharedPreferences("settings_ui", Context.MODE_PRIVATE) }
    var backupWritten by remember { mutableStateOf(prefs.getBoolean("backup_written", false)) }
    var examPickerRevision by rememberSaveable { mutableIntStateOf(0) }
    val enabled = model.loadError.isEmpty()
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val snapshot = model.exportSnapshot ?: model.exportText()
        model.exportSnapshot = null
        if (uri != null) scope.launch {
            runCatching { withContext(Dispatchers.IO) {
                val stream = context.contentResolver.openOutputStream(uri, "wt") ?: error("无法打开目标文件")
                stream.bufferedWriter(Charsets.UTF_8).use { it.write(snapshot) }
            } }.onSuccess {
                prefs.edit().putBoolean("backup_written", true).apply()
                backupWritten = true
                model.notify("JSON 已写入，请确认已另存到手机外")
            }.onFailure { model.notify("导出失败：${it.message}") }
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            runCatching { withContext(Dispatchers.IO) {
                val stream = context.contentResolver.openInputStream(uri) ?: error("无法打开文件")
                stream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val buffer = CharArray(8192)
                    val result = StringBuilder()
                    while (true) {
                        val count = reader.read(buffer)
                        if (count < 0) break
                        result.append(buffer, 0, count)
                        require(result.length <= CheckinCore.MAX_TEXT) { "备份超过 5 MB，请检查是否选错文件" }
                    }
                    result.toString()
                }
            } }.onSuccess(model::stage).onFailure { model.notify("无法读取：${it.message}") }
        }
    }
    val requestNotificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            reminder.setEnabled(true)
            model.notify("已开启每日提醒（${reminder.settings.formattedTime}）")
        } else {
            reminder.setEnabled(false)
            model.notify("未授予通知权限，请在系统设置开启")
        }
    }
    Section("外观主题") {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AppTheme.entries.forEach { theme ->
                ThemePreviewCard(theme, appearance.theme == theme) { appearance.select(theme) }
            }
        }
    }
    val reminderSettings = reminder.settings
    Section(
        "打卡提醒",
        badge = if (reminderSettings.enabled) reminderSettings.formattedTime else "已关闭",
        badgeColor = if (reminderSettings.enabled) webColors.accent else webColors.sub,
        badgeBackground = if (reminderSettings.enabled) webColors.chipBlue else webColors.bg,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("每日最低线提醒", Modifier.weight(1f), fontSize = 14.sp, color = webColors.text)
            Switch(
                checked = reminderSettings.enabled,
                onCheckedChange = { wantEnable ->
                    if (!wantEnable) {
                        reminder.setEnabled(false)
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
                        reminder.setEnabled(false)
                        model.notify("系统通知已关闭，请先在系统设置开启")
                        openNotificationSettings(context)
                    } else {
                        reminder.setEnabled(true)
                        model.notify("已开启每日提醒（${reminderSettings.formattedTime}）")
                    }
                },
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("提醒时间", Modifier.weight(1f), fontSize = 14.sp, color = webColors.sub)
            WebButton(
                reminderSettings.formattedTime,
                {
                    TimePickerDialog(
                        context,
                        { _, hour, minute -> reminder.setTime(hour, minute) },
                        reminderSettings.hour,
                        reminderSettings.minute,
                        true,
                    ).show()
                },
                enabled = reminderSettings.enabled,
                accessibilityLabel = "选择提醒时间",
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip("未达标才提醒", webColors.accent, webColors.chipBlue)
            Chip("每周备份提醒", webColors.sub, webColors.bg)
        }
        if (reminderSettings.enabled && !CheckinNotifications.hasPermission(context)) {
            Spacer(Modifier.height(8.dp))
            Banner("系统通知权限未开启") {
                WebButton("去开启", { openNotificationSettings(context) })
            }
        }
    }
    Section("初试日期", badge = "预计", badgeColor = webColors.orange, badgeBackground = webColors.chipOrange) {
        fun validExamDate(date: String): Boolean = CheckinCore.validDate(date) && date >= model.plan.start && date <= "2028-08-31"
        SaveField("初试日期", model.plan.exam(model.state), "exam-$examPickerRevision", enabled, showLabel = false, placeholder = "YYYY-MM-DD",
            trailing = {
                Box(Modifier.size(32.dp).semantics { contentDescription = "选择初试日期" }.clickable(enabled = enabled) {
                focus.clearFocus()
                val value = LocalDate.parse(model.plan.exam(model.state))
                val dialog = DatePickerDialog(context, { _, year, month, day ->
                    val date = LocalDate.of(year, month + 1, day).toString()
                    if (!validExamDate(date)) model.notify("初试日期须在 ${model.plan.start} 至 2028-08-31 之间")
                    else {
                        examPickerRevision++
                        model.edit { it.obj("settings").put("exam", date) }
                    }
                }, value.year, value.monthValue - 1, value.dayOfMonth)
                val startDate = LocalDate.parse(model.plan.start)
                val minCal = java.util.Calendar.getInstance().apply {
                    clear()
                    set(startDate.year, startDate.monthValue - 1, startDate.dayOfMonth, 0, 0, 0)
                }
                val maxCal = java.util.Calendar.getInstance().apply {
                    clear()
                    set(2028, java.util.Calendar.AUGUST, 31, 23, 59, 59)
                    set(java.util.Calendar.MILLISECOND, 999)
                }
                dialog.datePicker.minDate = minCal.timeInMillis
                dialog.datePicker.maxDate = maxCal.timeInMillis
                dialog.show()
                }, contentAlignment = Alignment.Center) { CalendarIcon() }
            }) { date ->
            when {
                !CheckinCore.validDate(date) -> model.notify("初试日期格式错误")
                !validExamDate(date) -> model.notify("初试日期须在 ${model.plan.start} 至 2028-08-31 之间")
                else -> model.edit { it.obj("settings").put("exam", date) }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("非官方", webColors.orange, webColors.chipOrange)
            Spacer(Modifier.weight(1f))
            WebLinkButton("研招网公告", "https://yz.chsi.com.cn/")
        }
    }
    Section("单词第一轮") {
        val settings = model.state.obj("settings")
        val words = wordProgress(model.state, model.today)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("累计已背", color = webColors.sub, fontSize = 12.sp)
            Spacer(Modifier.weight(1f))
            Text("${words.total} 个", color = webColors.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(8.dp))
        SaveField("起始已背（个）", settings.optInt("wordBase", CheckinCore.DEFAULT_WORD_BASE).toString(),
            "wordBase", enabled, integer = true) { value ->
            val parsed = value.toIntOrNull()
            val currentGoal = settings.optInt("wordGoal", CheckinCore.DEFAULT_WORD_GOAL)
            when {
                parsed == null || parsed !in 0..20000 -> model.notify("单词基数须为 0–20000 的整数")
                parsed >= currentGoal -> model.notify("起始已背须小于第一轮目标（当前目标 $currentGoal 个）")
                else -> model.edit { it.obj("settings").put("wordBase", parsed) }
            }
        }
        Spacer(Modifier.height(8.dp))
        SaveField("第一轮目标（个）", settings.optInt("wordGoal", CheckinCore.DEFAULT_WORD_GOAL).toString(),
            "wordGoal", enabled, integer = true) { value ->
            val parsed = value.toIntOrNull()
            val currentBase = settings.optInt("wordBase", CheckinCore.DEFAULT_WORD_BASE)
            when {
                parsed == null || parsed !in 1..50000 -> model.notify("单词目标须为 1–50000 的整数")
                parsed <= currentBase -> model.notify("第一轮目标须大于起始已背（当前起始 $currentBase 个）")
                else -> model.edit { it.obj("settings").put("wordGoal", parsed) }
            }
        }
    }
    Section("固定每日任务（自定义）") {
        val recurring = model.state.arr("recur").values()
        recurring.forEach { item ->
            val name = item as String
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f), color = webColors.text)
                WebButton("停用", { retireTarget = name }, enabled = enabled)
            }
            Divider()
        }
        AddField("如：跟导师课题推进", enabled, "加入每天", validate = { name ->
            when {
                name in recurring -> "任务已存在"
                name.length > 200 -> "任务名请控制在 200 字以内"
                else -> null
            }
        }, add = model::addRecurringTask)
    }
    Section("补签卡", badge = "每月 2 张") {
        val left = model.plan.makeupLeft(model.today.take(7), model.state)
        val used = model.state.arr("mk").values().map { it as String }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Chip("已用 ${2 - left}", webColors.sub, webColors.bg)
            Chip("剩余 $left", if (left > 0) webColors.green else webColors.red,
                if (left > 0) webColors.chipGreen else webColors.chipRed)
        }
        if (used.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                used.takeLast(6).forEach { date -> Chip(date.substring(5), webColors.accent, webColors.chipBlue) }
            }
        }
    }
    Section("备份与恢复") {
        val backupDate = model.state.optLong("bk").let { if (it == 0L) "从未备份" else java.time.Instant.ofEpochMilli(it).atZone(CheckinCore.shanghai).toLocalDate().toString() }
        val needsBackup = CheckinCore.needsBackup(model.state, System.currentTimeMillis())
        val c = webColors
        Text(buildAnnotatedString {
            append("数据存在本机。上次备份：")
            if (model.state.optLong("bk") == 0L) withStyle(SpanStyle(color = c.amber, fontWeight = FontWeight.Bold)) { append(backupDate) }
            else append(backupDate)
            append("。")
            if (needsBackup) withStyle(SpanStyle(color = c.amber, fontWeight = FontWeight.Bold)) { append("建议现在备份一次。") }
        }, color = c.sub, fontSize = 13.sp, lineHeight = 20.sp)
        Spacer(Modifier.height(10.dp))
        WebButton(if (enabled) "⬇️ 导出备份（下载 JSON）" else "⬇️ 导出原始存档 JSON", {
            model.exportSnapshot = model.exportText()
            export.launch("kaoyan-checkin-${CheckinCore.today()}.json")
        }, Modifier.fillMaxWidth(), big = true)
        if (backupWritten && enabled) {
            Spacer(Modifier.height(10.dp))
            WebButton("已确认另存到手机外", {
                model.confirmBackup()
                prefs.edit().remove("backup_written").apply()
                backupWritten = false
            }, Modifier.fillMaxWidth(), big = true)
        }
        Spacer(Modifier.height(14.dp))
        Text("备份提醒周期", fontSize = 11.5.sp, color = webColors.sub)
        var menu by remember { mutableStateOf(false) }
        Box(Modifier.fillMaxWidth()) {
            val shape = RoundedCornerShape(10.dp)
            Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).clip(shape).background(c.bg).border(1.dp, c.line, shape)
                .clickable(enabled = enabled) { menu = true }.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${model.state.obj("settings").optInt("backupDays", 7)} 天", Modifier.weight(1f), color = c.text, fontSize = 16.sp)
                Text("⌄", color = c.text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                listOf(7, 14, 30).forEach { days -> DropdownMenuItem(text = { Text("$days 天") }, onClick = {
                    menu = false; model.edit { it.obj("settings").put("backupDays", days) }
                }) }
            }
        }
        Spacer(Modifier.height(18.dp))
        Text("从 JSON 文件恢复", fontSize = 11.5.sp, color = webColors.sub)
        WebButton("选择网页导出的 JSON 文件", { pick.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }, Modifier.fillMaxWidth(), big = true)
        Spacer(Modifier.height(12.dp))
        Text("也可以粘贴备份文本", color = webColors.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        WebInput(pasted, { pasted = it }, "把备份 JSON 粘贴到这里…", Modifier.fillMaxWidth(), singleLine = false, minHeight = 70.dp)
        Spacer(Modifier.height(10.dp))
        WebButton("检查备份内容", { model.stage(pasted) }, Modifier.fillMaxWidth(), enabled = pasted.isNotBlank(), big = true)
        model.preview?.let { preview ->
            Spacer(Modifier.height(10.dp))
            Text("已检查：${preview.obj("days").length()} 天记录 · ${preview.arr("scores").length()} 次模考 · ${preview.obj("weeks").length()} 周目标", fontWeight = FontWeight.Bold, color = webColors.text)
            val dates = preview.obj("days").namesList().sorted()
            if (dates.isNotEmpty()) Tip("${dates.first()} 至 ${dates.last()}")
            Tip("合并：每天、每周取较新记录；章节、成绩等按整份备份时间选择。完整恢复：整份替换。导入前保留一份本机恢复副本。")
            if (!enabled) Tip("本机存档异常，导入将使用完整恢复，并保留原始存档。")
            Spacer(Modifier.height(10.dp))
            if (enabled) {
                WebButton("合并这份备份", { confirm = "merge" }, Modifier.fillMaxWidth(), big = true, primary = true)
                Spacer(Modifier.height(10.dp))
            }
            WebButton("完整恢复这份备份", { confirm = "replace" }, Modifier.fillMaxWidth(), big = true, primary = !enabled)
        }
        var hasRecovery by remember { mutableStateOf(false) }
        LaunchedEffect(model.state, model.recoveryRaw) {
            hasRecovery = model.state.optString("_recovery", "").isNotEmpty() ||
                runCatching { JSONObject(model.recoveryRaw ?: "{}").optString("_recovery", "").isNotEmpty() }.getOrDefault(false) ||
                withContext(Dispatchers.IO) { !CheckinRepository.get(context).readRecovery().isNullOrEmpty() }
        }
        Spacer(Modifier.height(10.dp))
        WebButton("恢复上次导入前的副本", { confirm = "previous" }, Modifier.fillMaxWidth(), enabled = hasRecovery, big = true)
        Spacer(Modifier.height(18.dp))
        Text("危险操作", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = webColors.text)
        Spacer(Modifier.height(8.dp))
        Tip("清空打卡、章节、成绩、补签与恢复副本；保留固定任务和设置。请先导出备份。")
        Spacer(Modifier.height(10.dp))
        WebButton("清空打卡数据", { confirm = "wipe" }, Modifier.fillMaxWidth(), enabled, big = true, danger = true)
    }
    AiSettingsSection(ai, model::notify)
    UpdateSettings(updates)
    Section("同步状态") {
        Tip("数据保存在本机，不会自动同步到网页或云。检查应用更新时会访问 GitHub；使用 AI 助手时仅向你配置的接口发送请求与学习快照。换手机或清除数据前，请导出 JSON 并保存到手机外。")
    }
    if (confirm.isNotEmpty()) {
        val action = confirm
        val title = when (action) {
            "merge" -> "确认合并？"
            "replace" -> "完整替换当前记录？"
            "previous" -> "恢复上次导入前副本？"
            "wipe_final" -> "再次确认清空？"
            else -> "确定清空打卡数据？"
        }
        val body = when (action) {
            "wipe" -> "清空不可撤销。是否已将 JSON 备份另存到手机外？"
            "wipe_final" -> "此操作将永久清空全部打卡、章节、成绩与恢复副本，且无法撤销。"
            else -> "当前数据会保留为新的本机恢复副本。每次只保留上一份，不是备份历史。"
        }
        ConfirmDialog(title, body, { if (confirm == action) confirm = "" }) {
            when (action) {
                "merge", "replace" -> model.import(action)
                "previous" -> model.restorePrevious()
                "wipe" -> confirm = "wipe_final"
                "wipe_final" -> model.wipe()
            }
        }
    }
    retireTarget?.let { name ->
        ConfirmDialog(
            "停止每天显示这项任务？",
            "过去的记录会保留。",
            { retireTarget = null },
        ) { model.retireTask(name) }
    }
}

private fun openNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    runCatching { context.startActivity(intent) }
}

/** A pair of miniature pages makes the light and dark variants visible before selecting. */
@Composable
private fun ThemePreviewCard(theme: AppTheme, selected: Boolean, onClick: () -> Unit) {
    val c = webColors
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.width(126.dp).clip(shape)
            .background(c.card)
            .border(if (selected) 2.dp else 1.dp, if (selected) c.accent else c.line, shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(9.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            MiniThemePreview(paletteFor(theme, false), Modifier.weight(1f))
            MiniThemePreview(paletteFor(theme, true), Modifier.weight(1f))
        }
        Text(theme.label, color = c.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text(if (selected) "使用中" else "点击切换", color = if (selected) c.accent else c.sub, fontSize = 11.sp, maxLines = 1)
    }
}

@Composable
private fun MiniThemePreview(palette: WebColors, modifier: Modifier = Modifier) {
    Column(modifier.height(54.dp).clip(RoundedCornerShape(8.dp)).background(palette.bg)) {
        Box(Modifier.fillMaxWidth().height(13.dp).background(palette.blue))
        Column(Modifier.padding(horizontal = 5.dp, vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(Modifier.fillMaxWidth(.8f).height(3.dp).background(palette.text, CircleShape))
            Box(Modifier.fillMaxWidth(.55f).height(3.dp).background(palette.sub, CircleShape))
            Box(Modifier.width(20.dp).height(6.dp).background(palette.accent, CircleShape))
        }
    }
}
