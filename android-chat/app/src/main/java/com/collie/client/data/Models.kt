package com.collie.client.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

enum class ConnectionState {
    UNPAIRED,
    CONNECTING,
    CONNECTED_LAN,
    CONNECTED_RELAY,
    HUB_SLEEPING_ON_RELAY,
    OFFLINE
}

enum class OutboxStatus {
    QUEUED,
    SENDING,
    FAILED
}

@Serializable
data class RouterView(
    val alive: Boolean = false,
    val status: String = "asleep",
    @SerialName("pane_id") val paneId: String = "",
    val kind: String = "",
    val context: Int = 0,
    @SerialName("rotate_at") val rotateAt: Int = 60,
    val handover: Boolean = false,
    val dreaming: Boolean = false,
    val replied: Boolean = false,
    @SerialName("turn_kind") val turnKind: String = "",
    val model: String = "",
    val effort: String = "",
    val pending: Boolean = false
)

@Serializable
data class DecisionPick(
    val state: String = "", // picked | custom | dismissed
    val text: String = "",
    val at: String = "",
    @SerialName("in_place") val inPlace: Boolean = false
)

@Serializable
data class Quote(
    val entry: String = "",
    val worker: String = "",
    val who: String = "",
    val text: String = ""
)

@Serializable
data class DeliveryReceipt(val state: String = "", val reason: String = "") {
    val problem get() = state in setOf("failed", "unknown", "interrupted", "offline")

    fun label(): String? = when (state) {
        "queued" -> "已收到 · 等待处理"
        "sending", "launching" -> "处理中 · 正在投递"
        "in_session", "delivered" -> "已送达 · 等待回复"
        "offline" -> "目标离线 · 等待重连"
        "failed" -> "投递失败 · " + reason.ifBlank { "检查连接后重试" }
        "unknown" -> "投递未确认 · 请先核对会话再重试"
        "interrupted" -> "处理已中断 · 请检查会话"
        else -> null
    }
}

@Serializable
data class ChatEntry(
    val id: String = "",
    val role: String = "collie", // user | collie | event
    val thread: String = "chat:main",
    val text: String = "",
    val at: String = "",
    val ref: String = "",
    val tone: String = "", // spawn | done | blocked | info | error
    val re: Quote? = null,
    val options: List<String> = emptyList(),
    val pick: DecisionPick? = null,
    @SerialName("in_place") val inPlace: Boolean = false,
    val files: List<String> = emptyList(),
    val check: Boolean = false,
    val channel: String = "",
    @SerialName("client_msg_id") val clientMsgId: String = "",
    val claps: Int = 0,
    val receipt: DeliveryReceipt? = null
) {
    val seqNum: Long
        get() = id.dropWhile { it.isLetter() }.toLongOrNull() ?: 0L
}

@Serializable
data class PendingItem(
    val id: String = "",
    val at: String = "",
    val summary: String = "",
    val options: List<String> = emptyList(),
    val check: Boolean = false
)

@Serializable
data class PinnedItem(
    val id: String = "",
    val at: String = "",
    val summary: String = "",
    val role: String = "collie"
)

@Serializable
data class WorkerItem(
    val name: String = "",
    val label: String = "",
    val kind: String = "",
    val machine: String = "",
    val cwd: String = "",
    val task: String = "",
    val thread: String = "chat:main",
    @SerialName("pane_id") val paneId: String = "",
    @SerialName("workspace_id") val workspaceId: String = "",
    @SerialName("created_by") val createdBy: String = "",
    @SerialName("created_at") val createdAt: String = "",
    val model: String = "",
    val effort: String = "",
    val status: String = "",
    @SerialName("last_report") val lastReport: String = "",
    val ended: Boolean = false,
    val session: String = ""
)

@Serializable
data class MachineItem(
    val id: String = "",
    val name: String = "",
    val os: String = "",
    val version: String = "",
    val agents: List<String> = emptyList(),
    val home: String = "",
    val local: Boolean = false,
    val online: Boolean = true
)

@Serializable
data class AgentPaneItem(
    @SerialName("pane_id") val paneId: String = "",
    @SerialName("workspace_id") val workspaceId: String = "",
    @SerialName("workspace_label") val workspaceLabel: String = "",
    val name: String = "",
    val label: String = "",
    val kind: String = "",
    val status: String = "",
    val cwd: String = "",
    val title: String = "",
    val topic: String = "",
    val session: String = "",
    @SerialName("is_agent") val isAgent: Boolean = true,
    val machine: String = ""
)

@Serializable
data class RelayStatusView(
    val enabled: Boolean = false,
    val url: String = "",
    @SerialName("insecure_tls") val insecureTls: Boolean = false,
    @SerialName("has_secret") val hasSecret: Boolean = false,
    val connected: Boolean = false,
    val since: String? = null,
    @SerialName("last_error") val lastError: String = ""
)

@Serializable
data class SuperView(
    val router: RouterView = RouterView(),
    val entries: List<ChatEntry> = emptyList(),
    val earlier: Boolean = false,
    val pending: List<PendingItem> = emptyList(),
    val pinned: List<PinnedItem> = emptyList(),
    @SerialName("last_read_entry_id") val lastReadEntryId: String = "",
    val workers: List<WorkerItem> = emptyList(),
    val queued: Int = 0,
    @SerialName("queued_router") val queuedRouter: Int = 0,
    val paused: Boolean = false,
    val relay: RelayStatusView? = null
)

@Serializable
data class PaneState(
    val ok: Boolean = true,
    val error: String = "",
    val agents: List<AgentPaneItem> = emptyList(),
    val shells: List<AgentPaneItem> = emptyList(),
    val machines: List<MachineItem> = emptyList(),
    @SerialName("last_read_entry_id") val lastReadEntryId: String = ""
)

@Serializable
data class MobileThreadItem(
    val id: String = "chat:main",
    val title: String = "",
    @SerialName("last_at") val lastAt: String = "",
    val subscribers: List<String> = emptyList(),
    @SerialName("active_workers") val activeWorkers: List<String> = emptyList(),
    val preview: String = ""
)

@Serializable
data class MobileBootstrapResponse(
    val ok: Boolean = false,
    @SerialName("hub_name") val hubName: String = "Collie Hub",
    val version: String = "",
    @SerialName("latest_n") val latestN: Long = 0L,
    @SerialName("super") val superView: SuperView = SuperView(),
    val state: PaneState = PaneState(),
    val threads: List<MobileThreadItem> = emptyList(),
    val relay: RelayStatusView? = null,
    val addresses: List<String> = emptyList()
)

@Serializable
data class MobileSyncResponse(
    val ok: Boolean = false,
    val thread: String = "chat:main",
    @SerialName("after_n") val afterN: Long = 0L,
    @SerialName("latest_n") val latestN: Long = 0L,
    val entries: List<ChatEntry> = emptyList(),
    @SerialName("resolved_picks") val resolvedPicks: Map<String, DecisionPick> = emptyMap(),
    val claps: Map<String, Int> = emptyMap(),
    val pending: List<PendingItem> = emptyList(),
    val pinned: List<PinnedItem> = emptyList(),
    @SerialName("last_read_entry_id") val lastReadEntryId: String = "",
    val router: RouterView = RouterView(),
    val workers: List<WorkerItem> = emptyList(),
    val machines: List<MachineItem> = emptyList(),
    val agents: List<AgentPaneItem> = emptyList(),
    val relay: RelayStatusView? = null
)

@Serializable
data class MobileThreadDetailResponse(
    val ok: Boolean = false,
    val thread: String = "chat:main",
    val entries: List<ChatEntry> = emptyList(),
    val workers: List<WorkerItem> = emptyList()
)

@Serializable
data class EarlierResponse(
    val entries: List<ChatEntry> = emptyList(),
    val more: Boolean = false
)

@Serializable
data class ApprovalChoice(
    val label: String = "",
    val text: String = "",
    val keys: List<String> = emptyList()
)

@Serializable
data class ApprovalPrompt(
    val prompt: String = "",
    val hint: String = "",
    val choices: List<ApprovalChoice> = emptyList()
)

@Serializable
data class SubagentMeta(
    val type: String = "",
    val role: String = "",
    val prompt: String = "",
    val model: String = "",
    val id: String = ""
)

@Serializable
data class PaneMessage(
    val kind: String = "", // user | assistant | tool | ask
    val text: String = "",
    val name: String = "",
    val options: List<String> = emptyList(),
    val input: String = "",
    val detail: String = "",
    val output: String = "",
    val error: Boolean = false,
    val subagent: SubagentMeta? = null
)

@Serializable
data class MobilePaneSnapshot(
    val ok: Boolean = false,
    @SerialName("pane_id") val paneId: String = "",
    val kind: String = "",
    val status: String = "",
    val structured: Boolean = false,
    val messages: List<PaneMessage> = emptyList(),
    @SerialName("screen_text") val screenText: String = "",
    val asking: Boolean = false,
    val approval: ApprovalPrompt? = null
)

@Serializable
data class OutboxAttachment(
    val name: String,
    val localCachePath: String,
    val mimeType: String,
    val uploadedRemotePath: String = ""
)

@Serializable
data class OutboxItem(
    val clientMsgId: String,
    val thread: String = "chat:main",
    val text: String,
    val reEntryId: String = "",
    val reWho: String = "",
    val rePreview: String = "",
    val isPick: Boolean = false,
    val machine: String = "",
    val kind: String = "",
    val model: String = "",
    val effort: String = "",
    val attachments: List<OutboxAttachment> = emptyList(),
    val createdAtMs: Long = System.currentTimeMillis(),
    val status: OutboxStatus = OutboxStatus.QUEUED,
    val errorText: String = ""
)
