package com.collie.client.ui.threads

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.collie.client.data.CollieRepository
import com.collie.client.data.RecentSession
import com.collie.client.data.recentRelativeTime
import com.collie.client.ui.components.*
import com.collie.client.ui.terminal.PaneTranscriptBubble
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecentSessionScreen(item: RecentSession, repository: CollieRepository, onBack: () -> Unit) {
    val store = repository.recentSessions
    val detail by store.detail.collectAsState()
    val scope = rememberCoroutineScope()
    val messages = if (detail.item?.key == item.key) detail.messages else emptyList()
    val listState = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun dismiss() = dismissKeyboard(focusManager, keyboard)
    fun back() { dismiss(); onBack() }
    val atBottom by remember { derivedStateOf { !listState.canScrollForward } }
    var initialized by remember(item.key) { mutableStateOf(false) }
    LaunchedEffect(item.key) { store.open(item) }
    DisposableEffect(item.key) { onDispose { store.closeDetail() } }
    LaunchedEffect(detail.loading, messages.size) {
        if (!initialized && !detail.loading && messages.isNotEmpty()) {
            withFrameNanos { }
            // Header is always present, even after all earlier history has been loaded.
            listState.scrollToItem(messages.size)
            initialized = true
        }
    }
    BackHandler { back() }
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        modifier = Modifier.fillMaxSize().clearFocusOnKeyboardDismiss(),
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Column {
                            Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium)
                            Text(buildString {
                                append("${item.source} · ${recentRelativeTime(item.updated)}")
                                if (item.cwd.isNotBlank()) append(" · ${item.cwd.trimEnd('/').substringAfterLast('/')}")
                            }, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = { back() }) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回会话列表")
                        }
                    },
                    actions = {
                        IconButton(onClick = { dismiss(); scope.launch { store.open(item) } },
                            enabled = !detail.loading && !detail.loadingEarlier) {
                            Icon(Icons.Outlined.Refresh, "刷新会话记录")
                        }
                    }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
            }
        },
        floatingActionButton = {
            AnimatedVisibility(visible = initialized && !atBottom) {
                FilledTonalButton(onClick = { scope.launch { listState.animateScrollToItem(messages.size) } }) {
                    Text("回到底部 ↓")
                }
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (detail.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (detail.error.isNotBlank()) {
                Text(detail.error, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp))
                TextButton(onClick = { scope.launch { store.open(item) } }, enabled = !detail.loading) { Text("重新加载") }
            }
            if (messages.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(if (detail.loading) "正在读取会话…" else if (detail.error.isNotBlank()) "暂时无法读取会话" else "这个会话暂无消息",
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().dismissKeyboardOnTap { dismiss() }.dismissKeyboardOnUserScroll { dismiss() },
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp,
                        bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item(key = "earlier-header") {
                        if (detail.earlier > 0) {
                            TextButton(onClick = {
                                dismiss()
                                // Preserve a message rather than the load button, whose height
                                // changes/disappears when the final page arrives.
                                val anchor = listState.layoutInfo.visibleItemsInfo.firstOrNull {
                                    it.index > 0 && it.key != "archive-note"
                                }
                                val previousIndex = anchor?.index ?: listState.firstVisibleItemIndex
                                val previousOffset = anchor?.let { -it.offset } ?: listState.firstVisibleItemScrollOffset
                                val previousCount = messages.size
                                scope.launch {
                                    store.loadEarlier()
                                    val addedCount = store.detail.value.messages.size - previousCount
                                    if (addedCount > 0) {
                                        withFrameNanos { }
                                        listState.scrollToItem(previousIndex + addedCount, previousOffset)
                                    }
                                }
                            }, enabled = !detail.loadingEarlier && !detail.loading, modifier = Modifier.fillMaxWidth()) {
                                Text(if (detail.loadingEarlier) "正在读取…" else "加载更早消息")
                            }
                        }
                    }
                    // Position from the tail survives prepends and duplicate messages.
                    itemsIndexed(messages, key = { index, _ -> "${item.key}:${messages.lastIndex - index}" }) { _, message ->
                        SelectionContainer { PaneTranscriptBubble(message) }
                    }
                    item(key = "archive-note") {
                        Text("以上为历史会话快照，如需继续推进请回到主对话", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp))
                    }
                }
            }
        }
    }
}
