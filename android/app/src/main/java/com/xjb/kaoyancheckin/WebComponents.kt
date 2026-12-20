package com.xjb.kaoyancheckin

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xjb.kaoyancheckin.ui.theme.webColors
import java.time.LocalDate
import java.util.Locale

internal fun hours(value: Double): String = String.format(Locale.ROOT, "%.1f", value)
internal fun shortDate(date: String): String = date.substring(5).replace('-', '/')
internal fun daysBetween(from: String, to: String): Long = java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse(from), LocalDate.parse(to))

// Web .card / h3: shared surface, hairline, shadow, and section heading.
@Composable
internal fun Section(
    title: String? = null,
    badge: String? = null,
    badgeColor: Color? = null,
    badgeBackground: Color? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = webColors
    Column(
        modifier.fillMaxWidth()
            .shadow(if (c.dark) 0.dp else 1.dp, RoundedCornerShape(18.dp))
            .background(c.card, RoundedCornerShape(18.dp))
            .border(1.dp, c.line, RoundedCornerShape(18.dp))
            .padding(14.dp),
    ) {
        if (title != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = c.sub)
                if (badge != null) Chip(badge, badgeColor ?: c.accent, badgeBackground ?: c.chipBlue)
            }
            Spacer(Modifier.height(10.dp))
        }
        content()
    }
}

@Composable
internal fun Tip(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = webColors.sub)
}

@Composable
internal fun Divider() { Spacer(Modifier.fillMaxWidth().height(1.dp).background(webColors.line)) }

// Web .btn and .bigbtn; disabled controls keep their size.
@Composable
internal fun WebButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    big: Boolean = false, primary: Boolean = false, danger: Boolean = false, hourButton: Boolean = false,
    accessibilityLabel: String? = null,
) {
    val c = webColors
    val bg = when { danger -> Color(0xFFEF4444).copy(alpha = .12f); primary -> c.blue; big || hourButton -> c.bg; else -> c.card }
    val fg = when { danger -> c.red; primary -> Color.White; else -> c.text }
    val shape = RoundedCornerShape(if (big || hourButton) 12.dp else 10.dp)
    Box(modifier.defaultMinSize(minWidth = 44.dp, minHeight = if (big) 46.dp else 44.dp)
        .alpha(if (enabled) 1f else .35f).clip(shape).background(bg)
        .then(if (!primary && !danger) Modifier.border(1.dp, c.line, shape) else Modifier)
        .semantics { if (accessibilityLabel != null) contentDescription = accessibilityLabel }
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(horizontal = if (big) 12.dp else 10.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        Text(text, color = fg, fontSize = if (hourButton) 20.sp else if (big) 15.sp else 13.sp,
            lineHeight = 20.sp, fontWeight = if (big) FontWeight.Bold else FontWeight.Normal, textAlign = TextAlign.Center)
    }
}

// Web .ck. The containing row carries the toggle semantics and a generous touch target.
@Composable
internal fun RoundCheck(checked: Boolean) {
    val c = webColors
    val fillColor by animateColorAsState(if (checked) c.blue else Color.Transparent, label = "checkFill")
    val borderColor by animateColorAsState(
        if (checked && !c.dark) c.blue else if (checked) c.accent else lerp(c.sub, c.line, 0.45f),
        label = "checkBorder",
    )
    val checkScale by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "checkScale",
    )
    Canvas(Modifier.size(22.dp)) {
        val stroke = 2.dp.toPx()
        drawCircle(fillColor)
        drawCircle(borderColor, style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
        if (checkScale > 0.05f) {
            val s = checkScale.coerceAtMost(1.08f)
            val cx = size.width * .5f
            val cy = size.height * .5f
            fun pt(fx: Float, fy: Float) = Offset(cx + (size.width * fx - cx) * s, cy + (size.height * fy - cy) * s)
            drawLine(Color.White, pt(.25f, .52f), pt(.43f, .70f), strokeWidth = stroke, cap = StrokeCap.Round)
            drawLine(Color.White, pt(.43f, .70f), pt(.77f, .31f), strokeWidth = stroke, cap = StrokeCap.Round)
        }
    }
}

@Composable
internal fun Chip(text: String, color: Color, background: Color, modifier: Modifier = Modifier) {
    Text(text, modifier.clip(CircleShape).background(background).padding(horizontal = 8.dp, vertical = 2.dp),
        color = color, fontWeight = FontWeight.SemiBold, fontSize = 11.sp, lineHeight = 16.sp,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun TaskRow(label: String, checked: Boolean, enabled: Boolean = true, tag: String? = null, bold: Boolean = false,
                     minimum: Boolean = false, onDelete: (() -> Unit)? = null,
                     trailing: (@Composable RowScope.() -> Unit)? = null, onChange: () -> Unit) {
    val c = webColors
    val haptic = LocalHapticFeedback.current
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = 56.dp)
            .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onChange()
            })
            .padding(horizontal = 2.dp, vertical = 10.dp), verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.padding(top = 2.dp)) { RoundCheck(checked) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(label, fontSize = 14.5.sp, lineHeight = 21.sp,
                    fontWeight = if (bold && !checked) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (checked) c.sub else c.text,
                    textDecoration = if (checked) TextDecoration.LineThrough else TextDecoration.None)
                if (minimum || tag != null || trailing != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (minimum) Chip("最低线", c.accent, c.chipBlue)
                        if (tag != null) {
                            val (fg, bg) = when (tag) {
                                "西综" -> c.blueTag to c.chipSubjectBlue
                                "英语" -> c.greenTag to c.chipGreen
                                "政治" -> c.orangeTag to c.chipOrange
                                "复试" -> c.redTag to c.chipRed
                                else -> c.purpleTag to c.chipPurple
                            }
                            Chip(tag, fg, bg)
                        }
                        trailing?.invoke(this)
                    }
                }
            }
        }
        if (onDelete != null) {
            WebButton("✕", onDelete, Modifier.padding(start = 4.dp, end = 2.dp), enabled = enabled,
                accessibilityLabel = "删除$label")
        }
    }
    Divider()
}

// Web input/textarea; callers choose how their value is saved.
@Composable
internal fun WebInput(
    value: String, onValueChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier,
    enabled: Boolean = true, numeric: Boolean = false, singleLine: Boolean = true,
    minHeight: androidx.compose.ui.unit.Dp = 44.dp, textAlign: TextAlign = TextAlign.Start,
    trailing: (@Composable () -> Unit)? = null, integer: Boolean = false,
    onDone: (() -> Unit)? = null,
) {
    val c = webColors
    val focus = LocalFocusManager.current
    BasicTextField(value = value, onValueChange = onValueChange, enabled = enabled, singleLine = singleLine,
        modifier = modifier.heightIn(min = minHeight).semantics { contentDescription = placeholder },
        textStyle = androidx.compose.ui.text.TextStyle(color = c.text, fontSize = 16.sp, lineHeight = 23.sp, textAlign = textAlign),
        cursorBrush = SolidColor(c.accent),
        keyboardOptions = KeyboardOptions(keyboardType = if (integer) KeyboardType.Number else if (numeric) KeyboardType.Decimal else KeyboardType.Text,
            imeAction = if (singleLine) ImeAction.Done else ImeAction.Default),
        keyboardActions = KeyboardActions(onDone = { if (onDone != null) onDone() else focus.clearFocus() }),
        decorationBox = { inner ->
            Row(Modifier.fillMaxWidth().heightIn(min = minHeight).clip(RoundedCornerShape(10.dp)).background(c.bg)
                .border(1.dp, c.line, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f), contentAlignment = if (textAlign == TextAlign.Center) Alignment.Center else Alignment.CenterStart) {
                    if (value.isEmpty()) Text(placeholder, fontSize = 16.sp, lineHeight = 23.sp, color = c.sub.copy(alpha = .8f))
                    inner()
                }
                trailing?.invoke()
            }
        })
}

@Composable
internal fun SaveField(label: String, saved: String, identity: String, enabled: Boolean = true, numeric: Boolean = false,
    singleLine: Boolean = true, showLabel: Boolean = true, placeholder: String = label,
    trailing: (@Composable () -> Unit)? = null, integer: Boolean = false, save: (String) -> Unit) {
    var draft by rememberSaveable(identity, saved) { mutableStateOf(saved) }
    val focus = LocalFocusManager.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (showLabel) Text(label, fontSize = 11.5.sp, color = webColors.sub)
        WebInput(draft, { draft = it }, placeholder, Modifier.fillMaxWidth(), enabled, numeric, singleLine,
            minHeight = if (singleLine) 44.dp else 70.dp, trailing = trailing, integer = integer,
            onDone = if (singleLine) {
                {
                    if (enabled && draft != saved) save(draft)
                    focus.clearFocus()
                }
            } else null)
        if (enabled && draft != saved) WebButton("保存$label", { save(draft) })
    }
}

@Composable
internal fun AutoSaveInput(model: CheckinViewModel, field: DraftField, saved: String, placeholder: String,
    modifier: Modifier = Modifier, enabled: Boolean = true, numeric: Boolean = false, singleLine: Boolean = true,
    textAlign: TextAlign = TextAlign.Start, integer: Boolean = false) {
    val focus = LocalFocusManager.current
    DisposableEffect(model, field) { onDispose { model.flushDraft(field) } }
    WebInput(model.draftValue(field, saved), { model.updateDraft(field, it) }, placeholder, modifier,
        enabled, numeric, singleLine, minHeight = if (singleLine) 44.dp else 70.dp, textAlign = textAlign, integer = integer,
        onDone = if (singleLine) { { model.flushDraft(field); focus.clearFocus() } } else null)
}

@Composable
internal fun AutoSaveField(model: CheckinViewModel, field: DraftField, label: String, saved: String,
    enabled: Boolean = true, singleLine: Boolean = true, showLabel: Boolean = true, placeholder: String = label) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (showLabel) Text(label, fontSize = 11.5.sp, color = webColors.sub)
        AutoSaveInput(model, field, saved, placeholder, Modifier.fillMaxWidth(), enabled, singleLine = singleLine)
    }
}

@Composable
internal fun AddField(
    placeholder: String,
    enabled: Boolean = true,
    button: String = "添加",
    draftKey: String = placeholder,
    validate: (String) -> String? = { null },
    add: (String) -> Unit,
) {
    var draft by rememberSaveable(draftKey) { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val trimmed = draft.trim()
    val error = if (trimmed.isEmpty()) null else validate(trimmed)
    val canAdd = enabled && trimmed.isNotEmpty() && error == null
    val submit = {
        if (canAdd) {
            add(trimmed)
            draft = ""
            focus.clearFocus()
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        WebInput(draft, { draft = it }, placeholder, Modifier.weight(1f), enabled = enabled, onDone = submit)
        WebButton(button, enabled = canAdd, onClick = submit)
    }
    if (error != null) Text(error, Modifier.padding(top = 4.dp), color = webColors.red, style = MaterialTheme.typography.bodySmall)
}

// Web .daynav: date picker is native while keeping the web row's appearance.
@Composable
internal fun DateNav(date: String, previous: () -> Unit, next: () -> Unit, current: () -> Unit,
    currentLabel: String, isCurrent: Boolean, datePicker: Boolean, canGoNext: Boolean = true, maxDate: String? = null,
    status: String? = null, statusColor: Color? = null, statusBackground: Color? = null, onDate: (String) -> Unit = {}) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
        WebButton("‹", previous, Modifier.size(48.dp), accessibilityLabel = if (datePicker) "上一天" else "上一周")
        if (datePicker) {
            Row(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
                .background(webColors.card).border(1.dp, webColors.line, RoundedCornerShape(10.dp))
                .clickable(role = Role.Button, onClickLabel = "选择日期") { showDatePicker(context, date, maxDate, onDate) }
                .padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(date, textAlign = TextAlign.Center, color = webColors.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    if (status != null) Chip(status, statusColor ?: webColors.accent, statusBackground ?: webColors.chipBlue)
                }
                Spacer(Modifier.width(4.dp))
                CalendarIcon()
            }
        } else {
            Text("${shortDate(date)} ~ ${shortDate(StudyPlan.addDays(date, 6))}", Modifier.weight(1f),
                textAlign = TextAlign.Center, color = webColors.text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        WebButton("›", next, Modifier.size(48.dp), enabled = canGoNext,
            accessibilityLabel = if (datePicker) "下一天" else "下一周")
        WebButton(currentLabel, current, Modifier.heightIn(min = 48.dp), enabled = !isCurrent, primary = !isCurrent)
    }
}

@Composable
internal fun WebLinkButton(text: String, url: String, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val context = LocalContext.current
    WebButton(text, { openWeb(context, url) }, modifier, enabled)
}

internal fun openWeb(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

@Composable
internal fun ConfirmDialog(title: String, message: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = { Text(message) },
        confirmButton = { TextButton(onClick = { confirm(); dismiss() }) { Text("确认") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } })
}

@Composable
internal fun CalendarIcon(modifier: Modifier = Modifier) {
    val color = webColors.text
    Canvas(modifier.size(18.dp)) {
        val stroke = 1.5.dp.toPx()
        val left = size.width * .14f
        val top = size.height * .19f
        val right = size.width * .86f
        val bottom = size.height * .88f
        drawRoundRect(color, topLeft = Offset(left, top), size = androidx.compose.ui.geometry.Size(right - left, bottom - top),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(1.dp.toPx()), style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
        drawLine(color, Offset(left, size.height * .38f), Offset(right, size.height * .38f), stroke)
        drawLine(color, Offset(size.width * .32f, size.height * .08f), Offset(size.width * .32f, size.height * .28f), stroke, cap = StrokeCap.Round)
        drawLine(color, Offset(size.width * .68f, size.height * .08f), Offset(size.width * .68f, size.height * .28f), stroke, cap = StrokeCap.Round)
    }
}

@Composable
internal fun Banner(text: String, type: String = "warn", action: (@Composable RowScope.() -> Unit)? = null) {
    val c = webColors
    val (fg, bg) = when (type) {
        "info" -> c.accent to c.blue.copy(alpha = .12f)
        "ok" -> c.green to Color(0xFF16A34A).copy(alpha = .14f)
        else -> c.amber to c.orange.copy(alpha = .12f)
    }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(bg).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text, Modifier.weight(1f), color = fg, fontSize = 13.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold)
        action?.invoke(this)
    }
}

@Composable
internal fun ProgressBar(progress: Float, modifier: Modifier = Modifier, height: androidx.compose.ui.unit.Dp = 6.dp) {
    val animated by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "progressFill",
    )
    Box(modifier.fillMaxWidth().height(height).clip(CircleShape).background(webColors.line)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(animated)
            .background(Brush.horizontalGradient(listOf(webColors.blue, webColors.progressHighlight)), CircleShape))
    }
}

@Composable
internal fun BarRow(label: String, value: String, progress: Float, color: Color, target: Float? = null) {
    val targetColor = webColors.accent
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, Modifier.widthIn(min = 44.dp), color = webColors.sub, fontSize = 12.5.sp)
        Box(Modifier.weight(1f).height(10.dp).clip(CircleShape).background(webColors.line)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(progress.coerceIn(0f, 1f)).background(color, CircleShape))
            if (target != null) {
                Canvas(Modifier.matchParentSize()) {
                    val x = size.width * target.coerceIn(0f, 1f)
                    drawLine(targetColor, Offset(x, 0f), Offset(x, size.height), 1.5.dp.toPx())
                }
            }
        }
        Text(value, Modifier.widthIn(min = 46.dp), textAlign = TextAlign.End, color = webColors.sub, fontSize = 11.5.sp, maxLines = 1)
    }
}

@Composable
internal fun SegmentedBar(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val c = webColors
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.card)
            .border(1.dp, c.line, RoundedCornerShape(12.dp)).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEachIndexed { index, label ->
            val active = selected == index
            Box(
                Modifier.weight(1f).heightIn(min = 40.dp).clip(RoundedCornerShape(9.dp))
                    .background(if (active) c.blue else Color.Transparent)
                    .selectable(active, role = Role.Tab, onClick = { onSelect(index) })
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, fontSize = 13.5.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    color = if (active) Color.White else c.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun SummaryMetric(value: String, label: String, color: Color, modifier: Modifier = Modifier) {
    val c = webColors
    Column(
        modifier.clip(RoundedCornerShape(10.dp)).background(c.bg).padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(value, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(label, fontSize = 11.sp, color = c.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
