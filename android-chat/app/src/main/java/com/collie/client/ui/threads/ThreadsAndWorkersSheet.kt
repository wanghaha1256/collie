package com.collie.client.ui.threads

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import com.collie.client.ui.components.CollieAvatar
import com.collie.client.ui.components.actionSurface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.collie.client.data.AgentPaneItem
import com.collie.client.data.MobileThreadItem
import com.collie.client.data.RouterView
import com.collie.client.data.WorkerItem
import com.collie.client.data.RecentSession
import com.collie.client.data.recentRelativeTime
import com.collie.client.ui.theme.AmberWarn
import com.collie.client.ui.theme.CobaltAccent
import com.collie.client.ui.theme.EmeraldOk
import com.collie.client.ui.theme.RoseError

@Composable
fun TopicDrawerSheet(
    threads: List<MobileThreadItem>,
    activeThread: String,
    hubName: String,
    onSelectThread: (String) -> Unit,
    recent: List<RecentSession>,
    recentLoading: Boolean,
    recentError: String,
    onRefreshRecent: () -> Unit,
    onSelectRecent: (RecentSession) -> Unit
) {
    var showAllRecent by rememberSaveable { mutableStateOf(false) }
    ModalDrawerSheet(
        modifier = Modifier.width(305.dp),
        drawerContainerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .padding(vertical = 12.dp)
        ) {
            Row(modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                CollieAvatar(Modifier.size(32.dp))
                Spacer(Modifier.width(10.dp))
                Column {
                Text(
                    text = hubName.ifBlank { "Collie 工作台" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "多话题抽屉 · 并行任务不串台",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            val displayThreads = threads.ifEmpty {
                listOf(MobileThreadItem(id = "chat:main", title = "主对话 · Collie"))
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                item(key = "topics-heading") {
                    Text("话题 · ${displayThreads.size}", style = MaterialTheme.typography.labelSmall,
                        fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
                }
                items(displayThreads, key = { it.id }) { item ->
                    val selected = item.id == activeThread
                    val bgColor = if (selected) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                    } else {
                        MaterialTheme.colorScheme.surface
                    }
                    Surface(
                        color = bgColor,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp)
                            .heightIn(min = 48.dp)
                            .semantics { this.selected = selected }
                            .actionSurface { onSelectThread(item.id) }
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = item.title.ifBlank { item.id },
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    fontSize = 14.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (item.activeWorkers.isNotEmpty()) {
                                    Surface(
                                        color = EmeraldOk.copy(alpha = 0.18f),
                                        shape = RoundedCornerShape(99.dp)
                                    ) {
                                        Text(
                                            text = "${item.activeWorkers.size} 在跑",
                                            color = EmeraldOk,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                            if (item.preview.isNotBlank()) {
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    text = item.preview,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                item(key = "recent-heading") {
                    Column(Modifier.padding(top = 18.dp)) {
                        HorizontalDivider(Modifier.padding(horizontal = 18.dp))
                        Row(
                            Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("最近会话 · ${recent.size}", style = MaterialTheme.typography.labelSmall,
                                fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            IconButton(onClick = onRefreshRecent, enabled = !recentLoading) {
                                Icon(Icons.Outlined.Refresh, contentDescription = "刷新最近会话")
                            }
                        }
                        if (recentLoading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 24.dp))
                        if (recentError.isNotBlank()) {
                            Text(recentError, color = MaterialTheme.colorScheme.error,
                                fontSize = 12.sp, modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
                            TextButton(onClick = onRefreshRecent, enabled = !recentLoading,
                                modifier = Modifier.padding(start = 12.dp)) { Text("重试更新") }
                        } else if (recent.isEmpty() && !recentLoading) {
                            Text("暂无最近会话", fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp))
                        }
                    }
                }
                items(if (showAllRecent) recent else recent.take(8), key = { "recent:${it.key}" }) { session ->
                    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp).heightIn(min = 48.dp)
                            .actionSurface { onSelectRecent(session) }) {
                        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                            Text(session.title, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(4.dp))
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                SourceBadge(when {
                                    session.source.contains("antigravity", true) -> "Antigravity"
                                    session.source.contains("codex", true) -> "Codex"
                                    session.source.contains("claude", true) -> "Claude"
                                    else -> session.source
                                })
                                Text(buildString {
                                    append("· ${recentRelativeTime(session.updated)}")
                                    if (session.cwd.isNotBlank()) append(" · ${session.cwd.trimEnd('/').substringAfterLast('/')}")
                                }, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
                if (recent.size > 8) item(key = "recent-more") {
                    TextButton(onClick = { showAllRecent = !showAllRecent }, modifier = Modifier.padding(start = 12.dp)) {
                        Text(if (showAllRecent) "收起" else "展开其余 ${recent.size - 8} 个")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkersBottomSheet(
    router: RouterView,
    workers: List<WorkerItem>,
    agents: List<AgentPaneItem>,
    onDismiss: () -> Unit,
    onOpenPane: (paneId: String, title: String) -> Unit,
    onStopWorker: (workerName: String) -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Agent 舰队与实时终端接管",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )

            // Resident Router Card
            if (router.alive && router.paneId.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                StatusDot(router.status)
                                Spacer(Modifier.width(6.dp))
                                Text("collie · 总管 Router", fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp)
                            }
                            Text(
                                text = "${router.kind} · 上下文 ${router.context}%/${router.rotateAt}%",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        FilledTonalButton(
                            onClick = { onOpenPane(router.paneId, "collie · 总管 Router") },
                            contentPadding = ButtonDefaults.TextButtonContentPadding
                        ) {
                            Icon(Icons.Outlined.Terminal, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("查看终端", fontSize = 12.5.sp)
                        }
                    }
                }
            }

            val activeOrRecent = workers.sortedWith(
                compareBy<WorkerItem> { it.ended }.thenByDescending { it.status == "blocked" }
            )

            if (activeOrRecent.isEmpty() && agents.isEmpty()) {
                Text(
                    text = "当前没有在跑的 Worker，直接在主对话发需求即可自动跨机并行派活。",
                    fontSize = 13.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp)
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.heightIn(max = 440.dp)
                ) {
                    items(activeOrRecent, key = { it.name }) { wk ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (wk.ended) 0.32f else 0.7f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        StatusDot(wk.status)
                                        Spacer(Modifier.width(7.dp))
                                        Text(
                                            text = wk.label.ifBlank { wk.name },
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 14.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = buildString {
                                                append(wk.kind)
                                                if (wk.machine.isNotBlank()) append("@${wk.machine}")
                                            },
                                            fontSize = 11.5.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }

                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (!wk.ended && wk.paneId.isNotBlank()) {
                                            FilledTonalButton(
                                                onClick = { onOpenPane(wk.paneId, wk.label.ifBlank { wk.name }) },
                                                contentPadding = ButtonDefaults.TextButtonContentPadding
                                            ) {
                                                Icon(
                                                    Icons.Outlined.Terminal,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(15.dp)
                                                )
                                                Spacer(Modifier.width(4.dp))
                                                Text(
                                                    if (wk.status == "blocked") "去确认" else "钻进会话",
                                                    fontSize = 12.sp
                                                )
                                            }
                                            IconButton(onClick = { onStopWorker(wk.name) }) {
                                                Icon(
                                                    Icons.Outlined.StopCircle,
                                                    contentDescription = "停止 Worker",
                                                    tint = RoseError,
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            }
                                        } else {
                                            Text(
                                                text = if (wk.ended) "已结束" else wk.status,
                                                fontSize = 12.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }

                                if (wk.task.isNotBlank()) {
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = wk.task,
                                        fontSize = 12.5.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    // Non-managed raw herdr agent panes if any
                    val knownPanes = activeOrRecent.mapNotNull { it.paneId.takeIf(String::isNotBlank) }.toSet() +
                        setOfNotNull(router.paneId.takeIf(String::isNotBlank))
                    val extraPanes = agents.filter { it.paneId.isNotBlank() && it.paneId !in knownPanes }
                    items(extraPanes, key = { "raw_${it.paneId}" }) { ap ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp).actionSurface {
                                    onOpenPane(ap.paneId, ap.topic.ifBlank { ap.name.ifBlank { ap.paneId } })
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = ap.topic.ifBlank { ap.name.ifBlank { ap.paneId } },
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 14.sp,
                                        maxLines = 1
                                    )
                                    Text(
                                        text = "${ap.kind} · ${ap.cwd}",
                                        fontSize = 11.5.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                }
                                Text("接管终端 →", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun StatusDot(status: String) {
    val color = when (status) {
        "working", "starting" -> CobaltAccent
        "blocked", "waiting" -> AmberWarn
        "failed", "error" -> RoseError
        "idle", "done" -> EmeraldOk
        else -> MaterialTheme.colorScheme.outline
    }
    Box(
        modifier = Modifier
            .size(9.dp)
            .clip(CircleShape)
            .background(color)
    )
}

@Composable
private fun SourceBadge(source: String) {
    val dark = isSystemInDarkTheme()
    val color = when {
        source.contains("codex", ignoreCase = true) -> if (dark) EmeraldOk else Color(0xFF176B49)
        source.contains("claude", ignoreCase = true) -> if (dark) MaterialTheme.colorScheme.primary else Color(0xFFA0442F)
        else -> if (dark) CobaltAccent else Color(0xFF285F9B)
    }
    Surface(color = color.copy(alpha = 0.14f), shape = RoundedCornerShape(6.dp)) {
        Text(source, color = color, fontSize = 10.sp, maxLines = 1,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp))
    }
}
