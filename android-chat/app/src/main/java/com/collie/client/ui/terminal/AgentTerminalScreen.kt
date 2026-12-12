package com.collie.client.ui.terminal

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.FilledTonalButton
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import com.collie.client.ui.components.*
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.collie.client.data.CollieRepository
import com.collie.client.data.MobilePaneSnapshot
import com.collie.client.data.PaneMessage
import com.collie.client.ui.components.RichMessageContent
import com.collie.client.ui.threads.StatusDot
import com.collie.client.ui.theme.AmberWarn
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private data class TermShortcutKey(
    val label: String,
    val keys: List<String> = emptyList(),
    val rawText: String = "",
    val sendEnter: Boolean = false
)

private val terminalShortcuts = listOf(
    TermShortcutKey("Esc", keys = listOf("esc")),
    TermShortcutKey("Ctrl+C", keys = listOf("ctrl+c")),
    TermShortcutKey("Tab", keys = listOf("tab")),
    TermShortcutKey("Enter", keys = listOf("enter")),
    TermShortcutKey("↑", keys = listOf("up")),
    TermShortcutKey("↓", keys = listOf("down")),
    TermShortcutKey("←", keys = listOf("left")),
    TermShortcutKey("→", keys = listOf("right")),
    TermShortcutKey("1", rawText = "1", sendEnter = true),
    TermShortcutKey("2", rawText = "2", sendEnter = true),
    TermShortcutKey("3", rawText = "3", sendEnter = true),
    TermShortcutKey("y", rawText = "y", sendEnter = true),
    TermShortcutKey("n", rawText = "n", sendEnter = true)
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AgentTerminalScreen(
    paneId: String,
    title: String,
    repository: CollieRepository,
    onBack: () -> Unit
) {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val imeVisible = WindowInsets.isImeVisible
    fun dismiss() = dismissKeyboard(focusManager, keyboard)
    fun back() { dismiss(); onBack() }
    BackHandler(enabled = !imeVisible) { back() }
    var snapshot by remember { mutableStateOf<MobilePaneSnapshot?>(null) }
    var showRawTerminal by remember { mutableStateOf(false) }
    var inputText by remember { mutableStateOf("") }
    var errorHint by remember { mutableStateOf("") }

    val msgListState = rememberLazyListState()
    val termVScroll = rememberScrollState()
    val termHScroll = rememberScrollState()

    val conversationAtBottom by remember { derivedStateOf {
        val info = msgListState.layoutInfo
        !msgListState.canScrollForward || (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= info.totalItemsCount - 3
    } }
    val terminalAtBottom by remember { derivedStateOf { termVScroll.maxValue - termVScroll.value <= 48 } }
    var followTerminal by remember { mutableStateOf(true) }
    LaunchedEffect(terminalAtBottom) { followTerminal = terminalAtBottom }
    val sendInput: () -> Unit = {
        val toSend = inputText.trim()
        if (toSend.isNotEmpty()) {
            inputText = ""
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            scope.launch {
                runCatching {
                    val cfg = repository.prefs.load()
                    if (showRawTerminal || snapshot?.structured != true) repository.api.sendPaneText(cfg, paneId, toSend, enter = true)
                    else repository.api.promptAgent(cfg, paneId, toSend)
                }.onFailure { errorHint = it.message ?: "发送失败" }
            }
        }
    }

    // Live polling loop while drill-down screen is open
    LaunchedEffect(paneId) {
        var firstLoad = true
        while (isActive) {
            val cfg = repository.prefs.load()
            runCatching {
                repository.api.fetchPaneSnapshot(cfg, paneId)
            }.onSuccess { snap ->
                val shouldFollowConversation = firstLoad || conversationAtBottom
                val shouldFollowTerminal = firstLoad || terminalAtBottom
                snapshot = snap
                followTerminal = shouldFollowTerminal
                errorHint = ""
                if (firstLoad) {
                    firstLoad = false
                    if (!snap.structured && snap.screenText.isNotBlank()) {
                        showRawTerminal = true
                    }
                }
                if (shouldFollowConversation && snap.messages.isNotEmpty() && !showRawTerminal) {
                    withFrameNanos { }
                    msgListState.scrollToItem(snap.messages.lastIndex)
                }
            }.onFailure { e ->
                errorHint = e.message ?: "读取终端状态失败"
            }
            delay(950L)
        }
    }

    LaunchedEffect(snapshot?.screenText, showRawTerminal) {
        if (showRawTerminal && followTerminal) {
            withFrameNanos { }
            termVScroll.scrollTo(termVScroll.maxValue)
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        modifier = Modifier.fillMaxSize().clearFocusOnKeyboardDismiss(),
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    ),
                    navigationIcon = {
                        IconButton(onClick = { back() }) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回主对话")
                        }
                    },
                    title = {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                StatusDot(snapshot?.status ?: "idle")
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    text = title,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = buildString {
                                    append(snapshot?.kind?.ifBlank { "shell" } ?: "连接中…")
                                    append(" · ")
                                    append(paneId)
                                },
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                )
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !showRawTerminal, onClick = { dismiss(); showRawTerminal = false }, label = { Text("对话") })
                    FilterChip(selected = showRawTerminal, onClick = { dismiss(); showRawTerminal = true }, label = { Text("终端") })
                }
            }
        },
        floatingActionButton = {
            AnimatedVisibility(visible = if (showRawTerminal) !terminalAtBottom else !conversationAtBottom) {
                FilledTonalButton(onClick = {
                    dismiss()
                    scope.launch {
                        if (showRawTerminal) { followTerminal = true; termVScroll.animateScrollTo(termVScroll.maxValue) }
                        else { snapshot?.messages?.lastIndex?.takeIf { it >= 0 }?.let { msgListState.animateScrollToItem(it) } }
                    }
                }) { Text("跟随最新输出 ↓") }
            }
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                ) {
                    // 1. Auto-detected Interactive Terminal Approval Card!
                    val approval = snapshot?.approval
                    if (snapshot?.asking == true && approval != null && approval.choices.isNotEmpty()) {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = AmberWarn.copy(alpha = 0.14f)
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                .border(1.dp, AmberWarn.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "终端正在等待你的确认：",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.5.sp,
                                    color = AmberWarn
                                )
                                if (approval.prompt.isNotBlank()) {
                                    Text(
                                        text = approval.prompt,
                                        fontSize = 12.5.sp,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                approval.choices.forEachIndexed { idx, choice ->
                                    Button(
                                        onClick = {
                                            dismiss()
                                            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                            scope.launch {
                                                runCatching {
                                                    repository.api.answerPaneDialog(
                                                        repository.prefs.load(),
                                                        paneId,
                                                        choiceIndex = idx
                                                    )
                                                }
                                            }
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = "${idx + 1}. ${choice.label}",
                                            fontSize = 13.sp,
                                            maxLines = 2
                                        )
                                    }
                                }
                                OutlinedButton(
                                    onClick = {
                                        dismiss()
                                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                        scope.launch {
                                            runCatching {
                                                repository.api.answerPaneDialog(
                                                    repository.prefs.load(),
                                                    paneId,
                                                    choiceIndex = null,
                                                    choiceText = "esc"
                                                )
                                            }
                                        }
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("按 Esc 取消弹窗", fontSize = 12.5.sp)
                                }
                            }
                        }
                    }

                    // 2. Tactile Native Terminal Shortcut Strip
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .systemGestureExclusion()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        terminalShortcuts.forEach { sk ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .actionSurface {
                                        dismiss()
                                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                        scope.launch {
                                            val cfg = repository.prefs.load()
                                            runCatching {
                                                if (sk.keys.isNotEmpty()) {
                                                    repository.api.sendPaneKeys(cfg, paneId, sk.keys)
                                                } else {
                                                    repository.api.sendPaneText(cfg, paneId, sk.rawText, sk.sendEnter)
                                                }
                                            }
                                        }
                                    }
                            ) {
                                Text(
                                    text = sk.label,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 12.5.sp,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp)
                                )
                            }
                        }
                    }

                    // 3. Direct Prompt / Terminal Input Box
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.Bottom
                    ) {
                        OutlinedTextField(
                            value = inputText,
                            onValueChange = { inputText = it },
                            placeholder = {
                                Text(
                                    if (showRawTerminal) "直接向此终端输入命令并回车…" else "向此 Agent 追加指令…",
                                    fontSize = 14.sp
                                )
                            },
                            maxLines = 4,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = { sendInput() }),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        IconButton(
                            onClick = sendInput,
                            enabled = inputText.isNotBlank()
                        ) {
                            Icon(
                                Icons.AutoMirrored.Outlined.Send,
                                contentDescription = "发送",
                                tint = if (inputText.isNotBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .dismissKeyboardOnTap { dismiss() }
                .dismissKeyboardOnUserScroll { dismiss() }
        ) {
            if (errorHint.isNotBlank()) {
                Text(
                    text = errorHint,
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                )
            }

            if (showRawTerminal || snapshot?.structured == false) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(8.dp)
                        .systemGestureExclusion()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF0B0E14))
                        .border(1.dp, Color(0xFF232A38), RoundedCornerShape(12.dp))
                        .testTag("terminal-output")
                        .verticalScroll(termVScroll)
                        .horizontalScroll(termHScroll)
                        .padding(12.dp)
                ) {
                    SelectionContainer {
                        Text(
                            text = snapshot?.screenText?.ifBlank { "(终端暂无输出)" } ?: "正在拉取实时终端画面…",
                            color = Color(0xFFD8DEE9),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 17.5.sp
                        )
                    }
                }
            } else {
                val msgs = snapshot?.messages.orEmpty()
                if (msgs.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = "暂无结构化对话记录，可切换「终端」查看原始屏幕",
                            fontSize = 13.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(24.dp)
                        )
                    }
                } else {
                    LazyColumn(
                        state = msgListState,
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        itemsIndexed(msgs, key = { index, _ -> "pane:$paneId:$index" }) { _, m ->
                            PaneTranscriptBubble(m)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PaneTranscriptBubble(m: PaneMessage) {
    var expandedTool by remember { mutableStateOf(false) }
    val rotation by animateFloatAsState(if (expandedTool) 180f else 0f, label = "tool expansion")
    when (m.kind) {
        "user" -> {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Surface(
                    shape = RoundedCornerShape(14.dp, 4.dp, 14.dp, 14.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.fillMaxWidth(0.88f)
                ) {
                    Text(
                        text = m.text,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        fontSize = 14.5.sp,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        }

        "tool" -> {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier
                    .fillMaxWidth()
                    .animateContentSize().heightIn(min = 48.dp)
                    .actionSurface { expandedTool = !expandedTool }
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = buildString {
                                append("🔧 ")
                                append(m.subagent?.role?.takeIf { it.isNotBlank() } ?: m.name.ifBlank { "Tool" })
                            },
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (m.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary
                        )
                        Icon(Icons.Outlined.ExpandMore, if (expandedTool) "收起详情" else "展开详情",
                            modifier = Modifier.rotate(rotation).size(24.dp))
                    }
                    if (m.input.isNotBlank()) {
                        Text(
                            text = m.input,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = if (expandedTool) 12 else 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (expandedTool && m.output.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = m.output,
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }

        else -> {
            Surface(
                shape = RoundedCornerShape(4.dp, 14.dp, 14.dp, 14.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    RichMessageContent(text = m.text.ifBlank { m.input })
                }
            }
        }
    }
}
