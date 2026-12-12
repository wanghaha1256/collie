package com.collie.client.ui.chat

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.InputChip
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import com.collie.client.ui.components.*
import android.net.Uri
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.DisposableEffect
import coil.ImageLoader
import com.collie.client.ui.components.buildChatImageLoader
import com.collie.client.data.AppUiState
import com.collie.client.data.ChatEntry
import com.collie.client.data.CollieRepository
import com.collie.client.data.ConnectionState
import com.collie.client.data.OutboxItem
import com.collie.client.data.OutboxStatus
import com.collie.client.data.Quote
import com.collie.client.ui.components.RichMessageContent
import com.collie.client.ui.components.copyTextToClipboard
import com.collie.client.ui.threads.TopicDrawerSheet
import com.collie.client.ui.threads.WorkersBottomSheet
import com.collie.client.ui.theme.AmberWarn
import com.collie.client.ui.theme.CobaltAccent
import com.collie.client.ui.theme.EmeraldOk
import com.collie.client.ui.theme.RoseError
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val chatterHideRegex = Regex("""\s(完成了一轮|等你确认|已停止|已退出|回来了（herdr 恢复了它的窗格）)$""")

private fun shouldShowEntry(e: ChatEntry): Boolean {
    if (e.role == "user" || e.role == "collie") return true
    if (e.role == "event") {
        if (e.ref == "collie" && e.tone == "info") return false
        if (e.ref.isNotBlank() && e.ref != "collie" &&
            (e.tone == "done" || e.tone == "info" || e.tone == "blocked") &&
            chatterHideRegex.containsMatchIn(e.text)
        ) {
            return false
        }
        return true
    }
    return false
}

private fun cleanUserDisplayText(raw: String): String {
    var t = raw
    val pickedIdx = t.indexOf("\n\n[The human picked")
    if (pickedIdx >= 0) t = t.substring(0, pickedIdx)
    return t.trim()
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(
    repository: CollieRepository,
    isActive: Boolean = true,
    onOpenPane: (paneId: String, title: String) -> Unit,
    onOpenRecent: (com.collie.client.data.RecentSession) -> Unit
) {
    val uiState by repository.state.collectAsState()
    val recentState by repository.recentSessions.state.collectAsState()
    val recent = remember(recentState.cache, uiState.workers) {
        com.collie.client.data.mergeRecentSessions(recentState.cache, uiState.workers)
    }
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val composerFocusRequester = remember { FocusRequester() }
    val imeVisible = WindowInsets.isImeVisible
    var isComposerFocused by remember { mutableStateOf(false) }
    var pendingFocusComposer by remember { mutableStateOf(false) }
    fun dismiss() = dismissKeyboard(focusManager, keyboardController)
    val openPane: (String, String) -> Unit = { id, title -> dismiss(); onOpenPane(id, title) }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    LaunchedEffect(drawerState.targetValue) {
        if (drawerState.targetValue == DrawerValue.Open) {
            dismiss()
            repository.refreshRecentSessions()
        }
    }
    val listState = rememberLazyListState()

    val imageLoader = remember(uiState.config.token, uiState.config.allowInsecureTls) {
        buildChatImageLoader(context, repository.api.buildImageClient(uiState.config))
    }

    DisposableEffect(imageLoader) { onDispose { imageLoader.shutdown() } }

    var composerText by remember { mutableStateOf("") }
    var replyQuote by remember { mutableStateOf<Quote?>(null) }
    val selectedUris = remember { mutableStateListOf<Uri>() }
    var showDispatchBar by remember { mutableStateOf(false) }
    var selectedMachine by remember { mutableStateOf("") }
    var selectedKind by remember { mutableStateOf("") }

    var showWorkersSheet by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var actionMenuEntry by remember { mutableStateOf<ChatEntry?>(null) }
    var expandStickyBar by remember { mutableStateOf(false) }

    val photoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 6)
    ) { uris ->
        selectedUris.addAll(uris)
    }

    val fileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        selectedUris.addAll(uris)
    }

    val visibleEntries = remember(uiState.entries) {
        uiState.entries.filter(::shouldShowEntry)
    }

    // Only a reply explicitly linked to this message confirms an answer.
    val answered = remember(visibleEntries) {
        visibleEntries.filter { it.role == "collie" }.mapNotNull { it.re?.entry }.toSet()
    }
    val entryIndexById = remember(visibleEntries) {
        visibleEntries.mapIndexed { index, chatEntry -> chatEntry.id to index }.toMap()
    }

    val atBottom by remember { derivedStateOf { !listState.canScrollForward } }
    var prevCount by remember(uiState.activeThread) { mutableStateOf(0) }
    var unreadCount by remember(uiState.activeThread) { mutableStateOf(0) }
    var highlightedEntry by remember { mutableStateOf<String?>(null) }
    val highlightAlpha = remember { Animatable(0f) }
    val headerCount = if (uiState.hasEarlier && uiState.activeThread == "chat:main") 1 else 0
    val visibleOutbox = uiState.outbox.filter { !it.isPick }
    val total = headerCount + visibleEntries.size + visibleOutbox.size
    // Key by the tail, not the total: prepending history must never pull the reader down.
    LaunchedEffect(uiState.activeThread, visibleEntries.lastOrNull()?.id, visibleOutbox.lastOrNull()?.clientMsgId) {
        if (!isActive) return@LaunchedEffect
        val count = visibleEntries.size + visibleOutbox.size
        val shouldFollow = prevCount == 0 || atBottom
        if (count > 0 && shouldFollow && uiState.scrollToEntryId == null) {
            withFrameNanos { }
            listState.scrollToItem((total - 1).coerceAtLeast(0))
            unreadCount = 0
        } else if (count > prevCount && prevCount > 0) unreadCount += count - prevCount
        prevCount = count
    }
    LaunchedEffect(uiState.scrollToEntryId, visibleEntries, isActive) {
        if (!isActive) return@LaunchedEffect
        val targetId = uiState.scrollToEntryId ?: return@LaunchedEffect
        val idx = entryIndexById[targetId] ?: return@LaunchedEffect
        listState.animateScrollToItem(idx + headerCount)
        repository.clearScrollTarget()
        highlightedEntry = targetId
        highlightAlpha.snapTo(0.22f)
        highlightAlpha.animateTo(0f, tween(1200))
        highlightedEntry = null
    }
    LaunchedEffect(atBottom, visibleEntries.lastOrNull()?.id, isActive) {
        if (atBottom && isActive) {
            unreadCount = 0
            if (uiState.activeThread == "chat:main")
                visibleEntries.lastOrNull()?.id?.let { repository.markReadUpTo(it) }
        }
    }
    LaunchedEffect(isActive) { if (!isActive) { pendingFocusComposer = false; dismiss() } }
    LaunchedEffect(pendingFocusComposer, actionMenuEntry, isActive) {
        if (pendingFocusComposer && actionMenuEntry == null && isActive) {
            // Sheet removal is committed before focus enters the composer.
            withFrameNanos { }; withFrameNanos { }
            composerFocusRequester.requestFocus()
            keyboardController?.show()
            pendingFocusComposer = false
        }
    }
    // Dialogs/sheets own their windows; the single main-page handler is gated behind them.
    BackHandler(enabled = isActive && !imeVisible && !showSettingsDialog &&
        !showWorkersSheet && actionMenuEntry == null &&
        (isComposerFocused || drawerState.isOpen || expandStickyBar || showDispatchBar ||
            (replyQuote != null && composerText.isBlank()) || uiState.activeThread != "chat:main")) {
        when {
            isComposerFocused -> dismiss()
            drawerState.isOpen -> scope.launch { drawerState.close() }
            expandStickyBar -> expandStickyBar = false
            showDispatchBar -> showDispatchBar = false
            replyQuote != null && composerText.isBlank() -> replyQuote = null
            uiState.activeThread != "chat:main" -> { dismiss(); repository.selectThread("chat:main") }
        }
    }
    val sendMessage: () -> Unit = {
        if (composerText.isNotBlank() || selectedUris.isNotEmpty()) {
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            val msg = composerText
            val uris = selectedUris.toList()
            val quote = replyQuote
            composerText = ""; selectedUris.clear(); replyQuote = null; showDispatchBar = false
            if (msg.isBlank()) dismiss()
            repository.enqueueMessage(text = msg, reQuote = quote, machine = selectedMachine,
                kind = selectedKind, uris = uris)
        }
    }

    val activeWorkerCount = remember(uiState.workers) {
        uiState.workers.count { !it.ended }
    }
    val blockedWorkerCount = remember(uiState.workers) {
        uiState.workers.count { !it.ended && it.status == "blocked" }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = isActive && (drawerState.isOpen || !imeVisible),
        drawerContent = {
            TopicDrawerSheet(
                threads = uiState.threads,
                activeThread = uiState.activeThread,
                hubName = uiState.config.hubName,
                recent = recent,
                recentLoading = recentState.loading,
                recentError = recentState.error,
                onRefreshRecent = repository::refreshRecentSessions,
                onSelectRecent = { item ->
                    dismiss()
                    // Keep the list under the transcript so Back restores its scroll position.
                    onOpenRecent(item)
                },
                onSelectThread = { threadId ->
                    dismiss()
                    repository.selectThread(threadId)
                    scope.launch { drawerState.close() }
                }
            )
        }
    ) {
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
                            IconButton(onClick = { dismiss(); scope.launch { drawerState.open() } }) {
                                Icon(Icons.Outlined.Menu, contentDescription = "话题抽屉")
                            }
                        },
                        title = {
                            Column {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = if (uiState.activeThread == "chat:main") {
                                            uiState.config.hubName
                                        } else {
                                            uiState.activeThread
                                        },
                                        modifier = Modifier.weight(1f, fill = false),
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    ConnectionPill(uiState.connectionState)
                                }
                                Text(
                                    text = routerSubtitle(uiState),
                                    fontSize = 11.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        },
                        actions = {
                            IconButton(onClick = { dismiss(); showWorkersSheet = true }) {
                                BadgedBox(
                                    badge = {
                                        if (activeWorkerCount > 0) {
                                            Badge(
                                                containerColor = if (blockedWorkerCount > 0) AmberWarn else CobaltAccent
                                            ) {
                                                Text("$activeWorkerCount")
                                            }
                                        }
                                    }
                                ) {
                                    Icon(Icons.Outlined.Terminal, contentDescription = "Worker 舰队与终端")
                                }
                            }
                            IconButton(onClick = { dismiss(); showSettingsDialog = true }) {
                                Icon(Icons.Outlined.Settings, contentDescription = "连接设置")
                            }
                        }
                    )

                    // Status banner when Hub is asleep on relay or reconnecting
                    if (uiState.statusBanner.isNotBlank()) {
                        Surface(
                            color = AmberWarn.copy(alpha = 0.16f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = uiState.statusBanner,
                                    fontSize = 12.sp,
                                    color = AmberWarn,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = { repository.startLiveSync() },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        Icons.Outlined.Refresh,
                                        contentDescription = "立即重连",
                                        tint = AmberWarn,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Sticky Pending Decisions & Pinned Bar
                    if (uiState.activeThread == "chat:main" &&
                        (uiState.pending.isNotEmpty() || uiState.pinned.isNotEmpty())
                    ) {
                        StickyPendingAndPinnedBar(
                            pendingCount = uiState.pending.size,
                            pinnedCount = uiState.pinned.size,
                            firstSummary = uiState.pending.firstOrNull()?.summary
                                ?: uiState.pinned.firstOrNull()?.summary.orEmpty(),
                            expanded = expandStickyBar,
                            pending = uiState.pending,
                            pinned = uiState.pinned,
                            onToggleExpand = { dismiss(); expandStickyBar = !expandStickyBar },
                            onDismissPending = { entryId ->
                                dismiss()
                                repository.dismissPending(entryId)
                            },
                            onJumpTo = { entryId ->
                                dismiss()
                                expandStickyBar = false
                                repository.requestScrollTo(entryId)
                            }
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                }
            },
            floatingActionButton = {
                AnimatedVisibility(visible = !atBottom && total > 0) {
                    FilledTonalButton(onClick = { dismiss(); scope.launch {
                        listState.animateScrollToItem((total - 1).coerceAtLeast(0)); unreadCount = 0
                    } }, shape = CircleShape) {
                        Text(if (unreadCount > 0) "回到底部 ↓ · $unreadCount 条新消息" else "回到底部 ↓")
                    }
                }
            },
            bottomBar = {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 2.dp
                ) {
                    Column(modifier = Modifier.fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))

                        // Quote Reply Preview
                        AnimatedVisibility(visible = replyQuote != null) {
                            replyQuote?.let { rq ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                                        .padding(horizontal = 14.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Outlined.Reply,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = "${rq.who.ifBlank { "引用" }}：${rq.text}",
                                        fontSize = 12.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(
                                        onClick = { replyQuote = null },
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(Icons.Outlined.Close, contentDescription = "取消引用", modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }

                        // Dispatch Target Selector (Machine & Agent Kind)
                        AnimatedVisibility(visible = showDispatchBar) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilledTonalButton(onClick = {
                                        dismiss()
                                        photoLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                                    }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                                        Icon(Icons.Outlined.AddPhotoAlternate, null, Modifier.size(20.dp))
                                        Spacer(Modifier.width(8.dp)); Text("相册")
                                    }
                                    FilledTonalButton(onClick = { dismiss(); fileLauncher.launch("*/*") },
                                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                                        Icon(Icons.Outlined.AttachFile, null, Modifier.size(20.dp))
                                        Spacer(Modifier.width(8.dp)); Text("文件")
                                    }
                                }
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    listOf(
                                        "" to "默认 Agent",
                                        "antigravity" to "Antigravity",
                                        "claude" to "Claude Code",
                                        "codex" to "Codex",
                                        "cursor" to "Cursor"
                                    ).forEach { (k, label) ->
                                        FilterChip(
                                            selected = selectedKind == k,
                                            onClick = { selectedKind = k },
                                            label = { Text(label, fontSize = 12.sp) }
                                        )
                                    }
                                }
                                if (uiState.machines.any { it.online }) {
                                    Row(
                                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        FilterChip(
                                            selected = selectedMachine.isEmpty(),
                                            onClick = { selectedMachine = "" },
                                            label = { Text("默认机器", fontSize = 12.sp) }
                                        )
                                        uiState.machines.filter { it.online }.forEach { m ->
                                            val mKey = if (m.local) "hub" else m.id
                                            FilterChip(
                                                selected = selectedMachine == mKey,
                                                onClick = { selectedMachine = mKey },
                                                label = { Text(m.name, fontSize = 12.sp) }
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Selected Attachment Chips
                        if (selectedUris.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                selectedUris.toList().forEachIndexed { idx, uri ->
                                    InputChip(selected = true, onClick = { selectedUris.remove(uri) },
                                        label = { Text("附件 ${idx + 1}") },
                                        trailingIcon = { Icon(Icons.Outlined.Close, "移除附件 ${idx + 1}", Modifier.size(18.dp)) })
                                }
                            }
                        }

                        if (selectedKind.isNotBlank() || selectedMachine.isNotBlank()) {
                            InputChip(selected = true,
                                onClick = { selectedKind = ""; selectedMachine = "" },
                                label = { Text("${selectedKind.ifBlank { "默认 Agent" }} @ ${uiState.machines.find { (if (it.local) "hub" else it.id) == selectedMachine }?.name ?: "默认机器"}") },
                                trailingIcon = { Icon(Icons.Outlined.Close, "重置派活目标", Modifier.size(18.dp)) },
                                modifier = Modifier.padding(horizontal = 12.dp))
                        }
                        // Main Input Row
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.Bottom
                        ) {
                            IconButton(onClick = { dismiss(); showDispatchBar = !showDispatchBar },
                                modifier = Modifier.size(48.dp)) {
                                BadgedBox(badge = {
                                    if (selectedKind.isNotBlank() || selectedMachine.isNotBlank()) Badge()
                                }) {
                                    Icon(Icons.Outlined.Add, "扩展：相册、文件与派活目标")
                                }
                            }

                            OutlinedTextField(
                                value = composerText,
                                onValueChange = { composerText = it },
                                placeholder = {
                                    Text(
                                        if (uiState.connectionState == ConnectionState.HUB_SLEEPING_ON_RELAY) {
                                            "输入需求（电脑唤醒后自动送达）…"
                                        } else {
                                            "交代任务或支持语音输入…"
                                        },
                                        fontSize = 14.5.sp
                                    )
                                },
                                maxLines = 5,
                                shape = RoundedCornerShape(22.dp),
                                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Default),
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                                    .focusProperties { canFocus = isActive }
                                    .focusRequester(composerFocusRequester)
                                    .onFocusChanged { isComposerFocused = it.isFocused }
                                    .onPreviewKeyEvent {
                                        if (it.type == KeyEventType.KeyDown && it.key == Key.Enter && (it.isCtrlPressed || it.isMetaPressed)) {
                                            sendMessage(); true
                                        } else false
                                    }
                            )

                            Spacer(Modifier.width(6.dp))
                            val canSend = composerText.isNotBlank() || selectedUris.isNotEmpty()
                            Surface(
                                shape = CircleShape,
                                color = if (canSend) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .actionSurface(enabled = canSend, shape = CircleShape, onClick = sendMessage)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.AutoMirrored.Outlined.Send,
                                        contentDescription = "发送",
                                        tint = if (canSend) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.outline,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            val lastReadSeq = remember(uiState.lastReadEntryId) {
                uiState.lastReadEntryId.dropWhile { it.isLetter() }.toLongOrNull() ?: 0L
            }
            val firstUnreadId = remember(visibleEntries, lastReadSeq) {
                if (lastReadSeq <= 0L) null
                else visibleEntries.firstOrNull { it.seqNum > lastReadSeq && it.role != "user" }?.id
            }

            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .dismissKeyboardOnTap { dismiss() }
                    .dismissKeyboardOnUserScroll { dismiss() }
            ) {
                if (uiState.hasEarlier && uiState.activeThread == "chat:main") {
                    item(key = "load_earlier") {
                        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            TextButton(
                                onClick = { repository.loadEarlierMessages() },
                                enabled = !uiState.loadingEarlier
                            ) {
                                Text(if (uiState.loadingEarlier) "正在拉取更早记录…" else "↑ 加载更早聊天记录")
                            }
                        }
                    }
                }

                items(visibleEntries, key = { it.id }) { entry ->
                    if (entry.id == firstUnreadId) {
                        UnreadDivider()
                        Spacer(Modifier.height(6.dp))
                    }

                    val isPinned = uiState.pinned.any { it.id == entry.id }
                    val isDismissed = uiState.activeThread == "chat:main" &&
                        uiState.pending.none { it.id == entry.id } &&
                        entry.pick == null &&
                        (entry.options.isNotEmpty() || entry.check)

                    when (entry.role) {
                        "event" -> {
                            TimelineEventRow(
                                entry = entry,
                                workers = uiState.workers,
                                onOpenWorkerPane = openPane
                            )
                        }

                        "user" -> {
                            SwipeableMessageBubble(
                                onTap = { dismiss() },
                                highlightAlpha = if (highlightedEntry == entry.id) highlightAlpha.value else 0f,
                                isUser = true,
                                answered = entry.id in answered,
                                working = entry.receipt?.state in listOf("in_session", "delivered") &&
                                    uiState.router.status == "working" && !uiState.router.replied &&
                                    visibleEntries.lastOrNull { it.role == "user" }?.id == entry.id,
                                entry = entry,
                                isPinned = isPinned,
                                imageLoader = imageLoader,
                                resolveFileUrl = { repository.api.filePreviewUrl(uiState.config, it) },
                                onSwipeReply = {
                                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                    replyQuote = Quote(entry = entry.id, who = "你", text = cleanUserDisplayText(entry.text).take(120))
                                    pendingFocusComposer = true
                                },
                                onLongPress = {
                                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                    dismiss()
                                    actionMenuEntry = entry
                                },
                                onJumpQuote = { targetId -> dismiss(); repository.requestScrollTo(targetId) },
                                onPickOption = {},
                                onDismissDecision = {},
                                isDecisionResolvedElsewhere = false
                            )
                        }

                        else -> {
                            SwipeableMessageBubble(
                                onTap = { dismiss() },
                                highlightAlpha = if (highlightedEntry == entry.id) highlightAlpha.value else 0f,
                                isUser = false,
                                entry = entry,
                                isPinned = isPinned,
                                imageLoader = imageLoader,
                                resolveFileUrl = { repository.api.filePreviewUrl(uiState.config, it) },
                                onSwipeReply = {
                                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                    replyQuote = Quote(entry = entry.id, who = "Collie", text = entry.text.take(120))
                                    pendingFocusComposer = true
                                },
                                onLongPress = {
                                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                    dismiss()
                                    actionMenuEntry = entry
                                },
                                onJumpQuote = { targetId -> dismiss(); repository.requestScrollTo(targetId) },
                                onPickOption = { chosenOpt ->
                                    dismiss()
                                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                    repository.enqueueMessage(
                                        text = chosenOpt,
                                        reQuote = Quote(entry = entry.id, who = "Collie", text = entry.text.take(80)),
                                        isPick = true
                                    )
                                },
                                onDismissDecision = {
                                    dismiss()
                                    repository.dismissPending(entry.id)
                                },
                                isDecisionResolvedElsewhere = isDismissed
                            )
                        }
                    }
                }

                // Optimistic Outbox Items (Queued / Sending / Failed)
                items(visibleOutbox, key = { "out_${it.clientMsgId}" }) { item ->
                    OutboxBubbleRow(
                        item = item,
                        onRetry = { repository.retryOutboxItem(item.clientMsgId) },
                        onCancel = { repository.cancelOutboxItem(item.clientMsgId) }
                    )
                }
            }
        }
    }

    if (showWorkersSheet) {
        WorkersBottomSheet(
            router = uiState.router,
            workers = uiState.workers,
            agents = uiState.agents,
            onDismiss = { showWorkersSheet = false },
            onOpenPane = { paneId, title ->
                showWorkersSheet = false
                openPane(paneId, title)
            },
            onStopWorker = { repository.stopWorker(it) }
        )
    }

    actionMenuEntry?.let { target ->
        val currentlyPinned = uiState.pinned.any { it.id == target.id }
        ModalBottomSheet(onDismissRequest = { actionMenuEntry = null }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ActionSheetItem(
                    icon = Icons.AutoMirrored.Outlined.Reply,
                    label = "引用并回复此条消息"
                ) {
                    replyQuote = Quote(
                        entry = target.id,
                        who = if (target.role == "user") "你" else "Collie",
                        text = cleanUserDisplayText(target.text).take(120)
                    )
                    actionMenuEntry = null
                    pendingFocusComposer = true
                }
                ActionSheetItem(
                    icon = Icons.Outlined.ContentCopy,
                    label = "复制消息全文"
                ) {
                    copyTextToClipboard(context, cleanUserDisplayText(target.text))
                    actionMenuEntry = null
                }
                ActionSheetItem(
                    icon = Icons.Outlined.PushPin,
                    label = if (currentlyPinned) "取消置顶 (Unpin)" else "置顶到顶部栏 (Pin)"
                ) {
                    repository.togglePin(target.id)
                    actionMenuEntry = null
                }
                if (target.role == "collie") {
                    ActionSheetItem(
                        icon = Icons.Outlined.ThumbUp,
                        label = "给这条汇报鼓掌 👏（夜间做梦作为正向记忆偏好）"
                    ) {
                        repository.clapEntry(target.id)
                        actionMenuEntry = null
                    }
                }
            }
        }
    }

    if (showSettingsDialog) {
        ConnectionSettingsDialog(
            repository = repository,
            onDismiss = { showSettingsDialog = false }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun SwipeableMessageBubble(
    isUser: Boolean,
    answered: Boolean = false,
    working: Boolean = false,
    onTap: () -> Unit,
    highlightAlpha: Float,
    entry: ChatEntry,
    isPinned: Boolean,
    imageLoader: ImageLoader,
    resolveFileUrl: (String) -> String,
    onSwipeReply: () -> Unit,
    onLongPress: () -> Unit,
    onJumpQuote: (String) -> Unit,
    onPickOption: (String) -> Unit,
    onDismissDecision: () -> Unit,
    isDecisionResolvedElsewhere: Boolean
) {
    val dragOffsetX = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    var triggered by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primary.copy(alpha = highlightAlpha), RoundedCornerShape(16.dp))) {
        val progress = (-dragOffsetX.value / 105f).coerceIn(0f, 1f)
        Icon(Icons.AutoMirrored.Outlined.Reply, "左滑引用", tint = if (triggered) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.CenterEnd).padding(end = 12.dp).size(32.dp).alpha(progress).scale(0.6f + 0.4f * progress))
    Row(
        modifier = Modifier.fillMaxWidth()
            .offset { IntOffset(dragOffsetX.value.roundToInt(), 0) }
            .pointerInput(entry.id) {
                var target = 0f
                fun rebound() { scope.launch { dragOffsetX.animateTo(0f, spring(dampingRatio = 0.72f, stiffness = 420f)) }; target = 0f; triggered = false }
                detectHorizontalDragGestures(
                    onDragEnd = { rebound() }, onDragCancel = { rebound() },
                    onHorizontalDrag = { change, amount ->
                        target = (target + amount * 0.55f).coerceIn(-140f, 0f)
                        if (target < -8f) change.consume()
                        val next = target
                        scope.launch { dragOffsetX.snapTo(next) }
                        if (next <= -105f && !triggered) {
                            triggered = true
                            view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                            onSwipeReply()
                        }
                    }
                )
            },
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        val bubbleBg = if (isUser) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surface
        }
        val textColor = if (isUser) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        }
        val shape = if (isUser) {
            RoundedCornerShape(16.dp, 4.dp, 16.dp, 16.dp)
        } else {
            RoundedCornerShape(4.dp, 16.dp, 16.dp, 16.dp)
        }

        Surface(
            shape = shape,
            color = bubbleBg,
            tonalElevation = 0.dp,
            border = if (!isUser) BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)) else null,
            modifier = Modifier
                .fillMaxWidth(if (isUser) 0.86f else 0.95f)
                .clip(shape)
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onTap,
                    onLongClick = onLongPress
                )
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Quote Reference Block
                entry.re?.let { q ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .actionSurface(enabled = q.entry.isNotBlank()) { onJumpQuote(q.entry) }
                    ) {
                        Row(modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .height(28.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(MaterialTheme.colorScheme.primary)
                            )
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = q.who.ifBlank { "引用" },
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = q.text,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                // Rich Markdown & Gesture-Safe Code Blocks
                RichMessageContent(
                    text = if (isUser) cleanUserDisplayText(entry.text) else entry.text,
                    files = entry.files,
                    textColor = textColor,
                    imageLoader = imageLoader,
                    resolveFileUrl = resolveFileUrl
                )

                if (isUser) {
                    val receipt = entry.receipt
                    val label = when {
                        answered -> "回复已完成"
                        receipt?.problem == true -> receipt.label()
                        working -> "处理中 · 等待回复"
                        else -> receipt?.label()
                    }
                    if (label != null) {
                        Text(label, style = MaterialTheme.typography.labelSmall,
                            color = if (!answered && receipt?.problem == true) MaterialTheme.colorScheme.error else textColor)
                    }
                }

                // Interactive One-Tap Decision Options (`--opt` & `--check`)
                if (!isUser && (entry.options.isNotEmpty() || entry.check)) {
                    val pick = entry.pick
                    if (pick != null && pick.state.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = EmeraldOk.copy(alpha = 0.14f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Outlined.CheckCircle,
                                    contentDescription = null,
                                    tint = EmeraldOk,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = when (pick.state) {
                                        "dismissed" -> if (entry.options.isEmpty()) "已阅" else "已忽略"
                                        "custom" -> "已回复"
                                        else -> "已拍板：${pick.text}"
                                    },
                                    fontSize = 12.5.sp,
                                    color = EmeraldOk,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    } else if (!isDecisionResolvedElsewhere) {
                        Spacer(Modifier.height(2.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            entry.options.forEachIndexed { idx, opt ->
                                if (idx == 0) {
                                    Button(
                                        onClick = { onPickOption(opt) },
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                                    ) {
                                        Text(opt, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                } else {
                                    FilledTonalButton(
                                        onClick = { onPickOption(opt) },
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = PaddingValues(horizontal = 13.dp, vertical = 8.dp)
                                    ) {
                                        Text(opt, fontSize = 13.5.sp)
                                    }
                                }
                            }
                            if (entry.options.isNotEmpty()) {
                                OutlinedButton(
                                    onClick = onSwipeReply,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.AutoMirrored.Outlined.Reply, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("自定义回复", fontSize = 13.5.sp)
                                }
                            }
                            OutlinedButton(
                                onClick = onDismissDecision,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(
                                    if (entry.options.isEmpty()) Icons.Outlined.CheckCircle else Icons.Outlined.Close,
                                    null, Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(if (entry.options.isEmpty()) "标为已阅" else "忽略", fontSize = 12.5.sp)
                            }
                        }
                    }
                }

                // Footer Metadata (Time, Pin, Claps)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isPinned) {
                        Text(
                            text = "📌 置顶 · ",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (entry.claps > 0) {
                        Text(
                            text = "👏 ${entry.claps} · ",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (entry.channel.isNotBlank()) {
                        Text(
                            text = "${entry.channel} · ",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = formatShortTime(entry.at),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
                    )
                }
            }
        }
    }
}
}

@Composable
private fun TimelineEventRow(
    entry: ChatEntry,
    workers: List<com.collie.client.data.WorkerItem>,
    onOpenWorkerPane: (paneId: String, title: String) -> Unit
) {
    val matchedWorker = remember(entry.ref, workers) {
        workers.find { it.name == entry.ref && !it.ended && it.paneId.isNotBlank() }
    }
    val accent = when (entry.tone) {
        "error" -> RoseError
        "blocked" -> AmberWarn
        "spawn" -> CobaltAccent
        "done" -> EmeraldOk
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = accent.copy(alpha = 0.11f),
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .clip(RoundedCornerShape(12.dp))
                .heightIn(min = 48.dp)
                .actionSurface(enabled = matchedWorker != null) {
                    matchedWorker?.let { onOpenWorkerPane(it.paneId, it.label.ifBlank { it.name }) }
                }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = entry.text,
                    fontSize = 12.5.sp,
                    color = accent,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (matchedWorker != null) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "查看终端 →",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = accent
                    )
                }
            }
        }
    }
}

@Composable
private fun OutboxBubbleRow(
    item: OutboxItem,
    onRetry: () -> Unit,
    onCancel: () -> Unit
) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Surface(
            shape = RoundedCornerShape(16.dp, 4.dp, 16.dp, 16.dp),
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
            modifier = Modifier.fillMaxWidth(0.84f)
        ) {
            Column(modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp)) {
                Text(
                    text = item.text.ifBlank { "[发送附件 × ${item.attachments.size}]" },
                    fontSize = 14.5.sp,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = when (item.status) {
                            OutboxStatus.SENDING -> "正在同步至本地 Hub…"
                            OutboxStatus.QUEUED -> item.errorText.ifBlank { "已入队 · 电脑或网络连通即自动发出" }
                            OutboxStatus.FAILED -> item.errorText.ifBlank { "发送受阻，等待重连" }
                        },
                        fontSize = 11.5.sp,
                        color = AmberWarn,
                        modifier = Modifier.weight(1f)
                    )
                    Row {
                        if (item.status != OutboxStatus.SENDING) {
                            Text(
                                text = "重试",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .actionSurface(onClick = onRetry)
                                    .padding(horizontal = 10.dp, vertical = 12.dp)
                            )
                            Text(
                                text = "取消",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .actionSurface(onClick = onCancel)
                                    .padding(horizontal = 10.dp, vertical = 12.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StickyPendingAndPinnedBar(
    pendingCount: Int,
    pinnedCount: Int,
    firstSummary: String,
    expanded: Boolean,
    pending: List<com.collie.client.data.PendingItem>,
    pinned: List<com.collie.client.data.PinnedItem>,
    onToggleExpand: () -> Unit,
    onDismissPending: (String) -> Unit,
    onJumpTo: (String) -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                        .heightIn(min = 48.dp)
                        .semantics { stateDescription = if (expanded) "已展开" else "已折叠" }
                        .actionSurface(onClick = onToggleExpand)
                ) {
                    if (pendingCount > 0) {
                        Surface(
                            color = MaterialTheme.colorScheme.primary,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = "$pendingCount 待拍板",
                                color = MaterialTheme.colorScheme.onPrimary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                    }
                    if (pinnedCount > 0) {
                        Text(
                            text = "📌 $pinnedCount",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        text = firstSummary,
                        fontSize = 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = if (expanded) "收起 ▲" else "展开 ▼",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 6.dp)
                    )
                }
                if (!expanded && pending.size == 1) {
                    PendingDismissButton(pending.single().summary) { onDismissPending(pending.single().id) }
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.padding(top = 8.dp).heightIn(max = 240.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    pending.forEach { p ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "⚡ ${if (p.check) "待确认" else "待拍板"}：${p.summary}",
                                    fontSize = 12.5.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                                        .actionSurface { onJumpTo(p.id) }
                                        .padding(horizontal = 10.dp, vertical = 7.dp)
                                )
                                PendingDismissButton(p.summary) { onDismissPending(p.id) }
                            }
                        }
                    }
                    pinned.forEach { pin ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp).actionSurface { onJumpTo(pin.id) }
                        ) {
                            Text(
                                text = "📌 置顶：${pin.summary}",
                                fontSize = 12.5.sp,
                                maxLines = 2,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PendingDismissButton(summary: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .semantics { contentDescription = "删除待确认：$summary" },
        contentPadding = PaddingValues(horizontal = 10.dp)
    ) {
        Text("删除", fontSize = 12.sp)
    }
}

@Composable
private fun UnreadDivider() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
        )
        Text(
            text = " 以下为未读新消息 ",
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 8.dp)
        )
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
        )
    }
}

@Composable
private fun ConnectionPill(state: ConnectionState) {
    val (label, color) = when (state) {
        ConnectionState.CONNECTED_LAN -> "局域网直连" to EmeraldOk
        ConnectionState.CONNECTED_RELAY -> "跳板机已同步" to CobaltAccent
        ConnectionState.HUB_SLEEPING_ON_RELAY -> "电脑休眠" to AmberWarn
        ConnectionState.CONNECTING -> "同步中" to CobaltAccent
        ConnectionState.OFFLINE -> "离线缓存" to MaterialTheme.colorScheme.onSurfaceVariant
        ConnectionState.UNPAIRED -> "未配对" to RoseError
    }
    Surface(
        shape = RoundedCornerShape(99.dp),
        color = color.copy(alpha = 0.16f)
    ) {
        Text(
            text = label,
            color = color,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun ActionSheetItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .heightIn(min = 48.dp).actionSurface(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Text(label, fontSize = 15.sp)
    }
}

@Composable
private fun ConnectionSettingsDialog(
    repository: CollieRepository,
    onDismiss: () -> Unit
) {
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    fun dismiss() = dismissKeyboard(focusManager, keyboardController)
    val saved = remember { repository.prefs.load() }
    var primaryUrl by remember { mutableStateOf(saved.primaryUrl) }
    var lanUrl by remember { mutableStateOf(saved.lanUrl) }
    var allowInsecure by remember { mutableStateOf(saved.allowInsecureTls) }

    AlertDialog(
        onDismissRequest = { dismiss(); onDismiss() },
        title = { Text("连接端点与设备管理") },
        text = {
            Column(modifier = Modifier.clearFocusOnKeyboardDismiss().dismissKeyboardOnTap { dismiss() },
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = primaryUrl,
                    onValueChange = { primaryUrl = it },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                    label = { Text("主地址（公网跳板机 Relay）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = lanUrl,
                    onValueChange = { lanUrl = it },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { dismiss() }),
                    label = { Text("局域网地址（同 Wi-Fi 自动优先）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("兼容自签 HTTPS 证书", fontSize = 13.5.sp)
                    Switch(checked = allowInsecure, onCheckedChange = { allowInsecure = it })
                }
                OutlinedButton(
                    onClick = {
                        dismiss(); onDismiss()
                        repository.disconnectAndClear()
                    },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = RoseError),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("退出当前 Hub 并清除本地缓存")
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                dismiss()
                repository.updateEndpoints(primaryUrl, lanUrl, allowInsecure)
                onDismiss()
            }) {
                Text("保存并重连")
            }
        },
        dismissButton = {
            TextButton(onClick = { dismiss(); onDismiss() }) {
                Text("取消")
            }
        }
    )
}

private fun routerSubtitle(st: AppUiState): String {
    val r = st.router
    return when {
        r.dreaming -> "Collie 正在回顾整理记忆（做梦中）…"
        r.handover -> "上下文达 ${r.context}%，正在交接新会话…"
        r.status == "working" && !r.replied -> "Collie 正在拆解处理你的消息…"
        r.status == "working" -> "Collie 后台巡检跟进中…"
        r.alive -> {
            val active = st.workers.count { !it.ended }
            if (active > 0) "$active 个 Worker 正在并行推进" else "总管在线 · 随时待命"
        }
        else -> "就绪 · 发消息即刻唤醒总管"
    }
}

private fun formatShortTime(iso: String): String {
    if (iso.length < 16) return ""
    // Extract MM-DD HH:MM from RFC3339 string cleanly
    val tIdx = iso.indexOf('T')
    if (tIdx < 10 || iso.length < tIdx + 6) return ""
    val md = iso.substring(5, 10)
    val hm = iso.substring(tIdx + 1, tIdx + 6)
    return "$md $hm"
}
