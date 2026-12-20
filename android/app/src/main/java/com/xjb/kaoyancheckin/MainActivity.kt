package com.xjb.kaoyancheckin

import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xjb.kaoyancheckin.ui.theme.WebTheme
import com.xjb.kaoyancheckin.ui.theme.webColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withTimeoutOrNull

class MainActivity : ComponentActivity() {
    private var openTodaySignal by mutableIntStateOf(0)
    private var openAiSignal by mutableIntStateOf(0)
    private var openProgressSignal by mutableIntStateOf(0)

    private fun handleWidgetIntent(intent: Intent?) {
        when {
            CheckinWidget.isOpenToday(intent) || CheckinWidget.isOpenFocusTimer(intent) -> {
                openTodaySignal++
                intent?.action = null
            }
            CheckinWidget.isOpenAi(intent) -> {
                openAiSignal++
                intent?.action = null
            }
            CheckinWidget.isOpenProgress(intent) -> {
                openProgressSignal++
                intent?.action = null
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        if (savedInstanceState == null) {
            handleWidgetIntent(intent)
        }
        val themeFactory = ThemeViewModel.factory(application)
        val reminderFactory = ReminderViewModel.factory(application)
        val timerFactory = FocusTimerViewModel.factory(application)
        val aiFactory = AiViewModel.factory(application)
        setContent {
            // Keep all ViewModels outside the theme provider so changing colors preserves drafts and navigation.
            val model: CheckinViewModel = viewModel()
            val updates: UpdateViewModel = viewModel()
            val appearance: ThemeViewModel = viewModel(factory = themeFactory)
            val reminder: ReminderViewModel = viewModel(factory = reminderFactory)
            val timer: FocusTimerViewModel = viewModel(factory = timerFactory)
            val ai: AiViewModel = viewModel(factory = aiFactory)
            WebTheme(theme = appearance.theme) {
                val colors = webColors
                LaunchedEffect(colors.bg, colors.card, colors.dark) {
                    window.setBackgroundDrawable(ColorDrawable(colors.bg.toArgb()))
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.auto(colors.bg.toArgb(), colors.bg.toArgb()) { colors.dark },
                        navigationBarStyle = SystemBarStyle.auto(colors.card.toArgb(), colors.card.toArgb()) { colors.dark },
                    )
                }
                CheckinApp(openTodaySignal, openAiSignal, openProgressSignal, model, updates, appearance, reminder, timer, ai)
            }
        }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleWidgetIntent(intent)
    }
}

@Composable
private fun CheckinApp(
    openTodaySignal: Int,
    openAiSignal: Int,
    openProgressSignal: Int,
    model: CheckinViewModel,
    updates: UpdateViewModel,
    appearance: ThemeViewModel,
    reminder: ReminderViewModel,
    timer: FocusTimerViewModel,
    ai: AiViewModel,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val snackbar = remember { SnackbarHostState() }
    val notices = remember { SnackbarHostState() }
    var onboardingDismissed by rememberSaveable { mutableStateOf(false) }
    DisposableEffect(context, lifecycle, model) {
        fun deliverWidgetNotice() {
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                WidgetNotice.take(context)?.let { message ->
                    model.notify(message)
                    CheckinWidget.refreshAll(context)
                }
            }
        }
        val preferences = WidgetNotice.preferences(context)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == WidgetNotice.MESSAGE) deliverWidgetNotice()
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) deliverWidgetNotice()
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        lifecycle.addObserver(observer)
        deliverWidgetNotice()
        onDispose {
            preferences.unregisterOnSharedPreferenceChangeListener(listener)
            lifecycle.removeObserver(observer)
        }
    }
    DisposableEffect(lifecycle, model, context) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    model.resume()
                    model.refresh()
                    updates.onResume()
                    runCatching { CheckinWidget.refreshAll(context) }
                }
                Lifecycle.Event.ON_PAUSE -> model.flushDrafts()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { model.flushDrafts(); lifecycle.removeObserver(observer) }
    }
    BackHandler(enabled = model.page != 0 || model.selected != model.today) {
        if (model.page != 0) model.page = 0 else model.selected = model.today
    }
    LaunchedEffect(openTodaySignal) {
        if (openTodaySignal > 0) { model.page = 0; model.selected = model.currentDay() }
    }
    LaunchedEffect(openAiSignal) {
        if (openAiSignal > 0) ai.openSheet()
    }
    LaunchedEffect(openProgressSignal) {
        if (openProgressSignal > 0) model.page = 2
    }
    UpdateDialog(updates, model::notify)
    if (ai.sheetOpen) {
        AiChatSheet(
            ai = ai,
            checkin = model,
            onOpenSettings = { model.page = 3 },
            onDismiss = { ai.closeSheet() },
        )
    }
    LaunchedEffect(model, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            model.events.collectLatest { notices.showSnackbar(it) }
        }
    }
    LaunchedEffect(model, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snapshotFlow { model.pendingUndo }.collectLatest { step ->
                if (step == null) return@collectLatest
                val remaining = UNDO_WINDOW_MS - (System.currentTimeMillis() - step.at)
                if (remaining <= 0 || remaining > UNDO_WINDOW_MS) {
                    model.dismissUndo(step.token)
                    return@collectLatest
                }
                notices.currentSnackbarData?.dismiss()
                val result = withTimeoutOrNull(minOf(6_000L, remaining)) {
                    snackbar.showSnackbar(step.message, actionLabel = "撤销", duration = SnackbarDuration.Indefinite)
                }
                if (result == SnackbarResult.ActionPerformed) model.undoTask(step)
                model.dismissUndo(step.token)
            }
        }
    }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                delay(CheckinCore.todayRefreshDelayMillis())
                model.resume()
            }
        }
    }
    val c = webColors
    var planSubPage by rememberSaveable { mutableIntStateOf(0) }
    var reviewSubPage by rememberSaveable { mutableIntStateOf(0) }
    val openStudyPlan = {
        planSubPage = 2
        model.page = 1
    }
    val hasData = remember(model.state) { CheckinCore.hasData(model.state) }
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    Column(Modifier.fillMaxSize().background(c.bg).imePadding()
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
        Header(model, onOpenAi = { ai.openSheet() })
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            if (!model.ready) CircularProgressIndicator(Modifier.align(Alignment.Center))
            else {
                val scrollKey = when (model.page) {
                    1 -> "plan-$planSubPage"
                    2 -> "review-$reviewSubPage"
                    else -> "tab-${model.page}"
                }
                val scrollState = key(scrollKey, openTodaySignal) { rememberScrollState() }
                Column(Modifier.widthIn(max = 540.dp).fillMaxWidth().verticalScroll(scrollState)
                    .padding(horizontal = 12.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (model.loadError.isNotEmpty()) Section("存档读取异常") {
                        Text(model.loadError, color = c.red)
                        WebButton("前往设置，导出原始存档或恢复", { model.page = 3 })
                    }
                    if (!hasData && model.page != 3 && !onboardingDismissed) Section {
                        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("开始使用", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = c.sub)
                            Box(
                                Modifier.defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                                    .clip(androidx.compose.foundation.shape.CircleShape)
                                    .clickable(role = Role.Button) { onboardingDismissed = true }
                                    .semantics { contentDescription = "关闭引导" },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("✕", color = c.sub, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            WebButton("导入网页备份", { model.page = 3 }, Modifier.weight(1f))
                            WebButton("直接开始打卡", {
                                onboardingDismissed = true
                                model.page = 0
                            }, Modifier.weight(1f), primary = true)
                        }
                    }
                    when (model.page) {
                        0 -> TodayScreen(model, timer, openStudyPlan) {
                            reviewSubPage = 0
                            model.page = 2
                        }
                        1 -> {
                            SegmentedBar(listOf("本周目标", "阶段节点", "学习计划"), planSubPage) { planSubPage = it }
                            when (planSubPage) {
                                0 -> WeekScreen(model)
                                1 -> MilestonesScreen(model)
                                else -> SubjectPlanScreen(model)
                            }
                        }
                        2 -> {
                            SegmentedBar(listOf("进度预测", "统计趋势"), reviewSubPage) { reviewSubPage = it }
                            if (reviewSubPage == 0) ProgressScreen(model, openStudyPlan) else StatsScreen(model)
                        }
                        else -> SettingsScreen(model, updates, appearance, reminder, ai)
                    }
                }
            }
            val hasSnackbar = notices.currentSnackbarData != null || snackbar.currentSnackbarData != null
            Column(
                Modifier.align(Alignment.BottomCenter).widthIn(max = 540.dp).fillMaxWidth()
                    .then(
                        if (hasSnackbar) {
                            Modifier.background(
                                Brush.verticalGradient(
                                    0f to c.bg.copy(alpha = 0f),
                                    0.22f to c.bg.copy(alpha = 0.88f),
                                    0.50f to c.bg,
                                    1f to c.bg,
                                ),
                            ).padding(top = 24.dp)
                        } else {
                            Modifier
                        }
                    ),
            ) {
                UndoSnackbarHost(notices, showScrim = false)
                UndoSnackbarHost(snackbar, showScrim = false)
            }
        }
        if (timer.state.active && model.page != 0 && !imeVisible) {
            FocusTimerMiniBar(
                timer = timer,
                onOpen = {
                    model.page = 0
                    model.selected = model.currentDay()
                },
            )
        }
        if (!imeVisible) {
            TabBar(model.page) { model.page = it }
        }
    }
}

@Composable
private fun FocusTimerMiniBar(timer: FocusTimerViewModel, onOpen: () -> Unit) {
    val c = webColors
    val s = timer.state
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(s.isRunning, s.sessionId, lifecycle) {
        if (!s.isRunning) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                tick++
                delay(1_000L)
            }
        }
    }
    val nowElapsed = remember(tick, s) { android.os.SystemClock.elapsedRealtime() }
    val nowWall = remember(tick, s) { System.currentTimeMillis() }
    val complete = s.isCountdownComplete(nowElapsed, nowWall)
    val clock = formatTimerClock(s.displayMillis(nowElapsed, nowWall))
    Column(Modifier.fillMaxWidth().background(c.card), horizontalAlignment = Alignment.CenterHorizontally) {
        Divider()
        Row(
            Modifier.widthIn(max = 540.dp).fillMaxWidth()
                .clickable(role = Role.Button, onClick = onOpen)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Chip(
                if (complete) "专注完成" else if (s.isRunning) "专注中" else "已暂停",
                if (complete) c.green else if (s.isRunning) c.accent else c.orange,
                if (complete) c.chipGreen else if (s.isRunning) c.chipBlue else c.chipOrange,
            )
            Text(s.subject, color = c.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.weight(1f))
            Text(
                clock,
                color = if (complete) c.green else c.text,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
            )
            Text("查看 ›", color = c.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

// Web .hd: fixed header; the top inset is painted with the same page background.
@Composable
private fun Header(model: CheckinViewModel, onOpenAi: () -> Unit) {
    val c = webColors
    val remaining = remember(model.ready, model.today, model.state) {
        if (model.ready) daysBetween(model.today, model.plan.exam(model.state)) else 0
    }
    val examYear = remember(model.ready, model.state) {
        if (model.ready) model.plan.exam(model.state).take(4) else ""
    }
    Column(Modifier.fillMaxWidth().background(c.bg)
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.widthIn(max = 540.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                if (examYear.isNotEmpty()) "考研打卡 · $examYear" else "考研打卡",
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge,
                color = c.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (model.ready) {
                Text(if (remaining >= 0) "距初试 $remaining 天" else "初试已结束",
                    Modifier.widthIn(max = 140.dp).background(c.blue, androidx.compose.foundation.shape.CircleShape)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    color = androidx.compose.ui.graphics.Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box(
                Modifier.defaultMinSize(minWidth = 44.dp, minHeight = 36.dp)
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .background(c.chipBlue)
                    .clickable(role = Role.Button, onClick = onOpenAi)
                    .semantics { contentDescription = "打开 AI 助手" }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("AI", color = c.accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
        Divider()
    }
}

@Composable
internal fun TabBar(selected: Int, onSelect: (Int) -> Unit) {
    val labels = listOf("今日", "计划", "复盘", "设置")
    val icons = listOf(R.drawable.tab_today, R.drawable.tab_week, R.drawable.tab_progress, R.drawable.tab_settings)
    val c = webColors
    Column(Modifier.fillMaxWidth().background(c.card), horizontalAlignment = Alignment.CenterHorizontally) {
        Divider()
        Row(Modifier.widthIn(max = 540.dp).fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))) {
            labels.forEachIndexed { index, label ->
                val active = selected == index
                Column(Modifier.weight(1f).heightIn(min = 58.dp).selectable(active, role = Role.Tab, onClick = { onSelect(index) })
                    .padding(top = 6.dp, bottom = 5.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)) {
                    Box(Modifier.width(48.dp).height(28.dp)
                        .clip(androidx.compose.foundation.shape.CircleShape)
                        .background(if (active) c.chipBlue else androidx.compose.ui.graphics.Color.Transparent),
                        contentAlignment = Alignment.Center) {
                        Icon(painterResource(icons[index]), contentDescription = null, Modifier.size(20.dp),
                            tint = if (active) c.accent else c.sub)
                    }
                    Text(label, color = if (active) c.accent else c.sub, fontSize = 11.sp,
                        lineHeight = 14.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
                }
            }
        }
    }
}
