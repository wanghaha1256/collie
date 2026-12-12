package com.collie.client.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong

@Serializable
data class ExternalSession(
    val id: String = "", val kind: String = "", val app: String = "",
    val title: String = "", val cwd: String = "", val machine: String = "",
    val session: String = "", val started: String = "", val updated: String = "",
    val live: Boolean = false, val status: String = ""
)

@Serializable
data class HistorySession(
    val id: String = "", val kind: String = "", val title: String = "",
    val name: String = "", val cwd: String = "", val machine: String = "",
    val session: String = "", val ended: String = ""
)

@Serializable
data class ExternalSessionsResponse(val sessions: List<ExternalSession> = emptyList())
@Serializable
data class HistorySessionsResponse(val sessions: List<HistorySession> = emptyList())

@Serializable
data class RecentSessionsCache(
    val external: List<ExternalSession> = emptyList(),
    val history: List<HistorySession> = emptyList()
)

data class RecentSession(
    val id: String, val historical: Boolean, val title: String, val source: String,
    val updated: String, val kind: String, val session: String, val cwd: String, val machine: String
) {
    val key: String get() = (if (historical) "h:" else "x:") + id
}

fun sessionTime(value: String): Long = runCatching { Instant.parse(value).toEpochMilli() }.getOrDefault(0L)

fun sessionKindLabel(kind: String): String = when (kind) {
    "agy", "antigravity" -> "Antigravity"
    "codex" -> "Codex"
    "claude" -> "Claude"
    else -> kind.ifBlank { "Agent" }
}

/** Match web renderSessions: live idle/unknown belong here; busy sessions do not.
 * Collie's workers are reached from its conversation. AGY CLI supersedes its ended record.
 */
fun mergeRecentSessions(
    cache: RecentSessionsCache, workers: List<WorkerItem> = emptyList()
): List<RecentSession> {
    val ownNames = workers.map { it.name }.toSet() + "collie"
    fun ownSession(kind: String, machine: String, session: String) = session.isNotBlank() &&
        workers.any { it.session == session && it.kind == kind && it.machine == machine }
    val agyCliSessions = cache.external.filter { it.app == "Antigravity CLI" }
        .map { it.machine to it.session }.toSet()
    val external = cache.external.filter {
        it.id.isNotBlank() && !(it.live && it.status != "idle" && it.status != "unknown") &&
            !ownSession(it.kind, it.machine, it.session)
    }.map {
        RecentSession(it.id, false,
            it.title.ifBlank { it.cwd.trimEnd('/').substringAfterLast('/').ifBlank { sessionKindLabel(it.kind) } },
            it.app.ifBlank { sessionKindLabel(it.kind) }, it.updated.ifBlank { it.started },
            it.kind, it.session, it.cwd, it.machine)
    }
    val history = cache.history.filter {
        it.id.isNotBlank() && it.name !in ownNames && !ownSession(it.kind, it.machine, it.session) &&
            !(it.kind == "agy" && (it.machine to it.session) in agyCliSessions)
    }.map {
        RecentSession(it.id, true,
            it.title.ifBlank { it.name.ifBlank { it.cwd.trimEnd('/').substringAfterLast('/').ifBlank { sessionKindLabel(it.kind) } } },
            sessionKindLabel(it.kind), it.ended, it.kind, it.session, it.cwd, it.machine)
    }
    return (external + history).sortedByDescending { sessionTime(it.updated) }.distinctBy { it.key }
}

fun recentRelativeTime(value: String, now: Long = System.currentTimeMillis()): String {
    val at = sessionTime(value)
    if (at == 0L) return "时间未知"
    val minutes = ((now - at).coerceAtLeast(0L) / 60_000L)
    return when {
        minutes < 1 -> "刚刚"
        minutes < 60 -> "${minutes} 分钟前"
        minutes < 1440 -> "${minutes / 60} 小时前"
        else -> "${minutes / 1440} 天前"
    }
}

// snapshot returns a *full initial patch* (base/from/msgs), not MobilePaneSnapshot.
@Serializable
data class ExternalTranscriptSnapshot(
    val base: Int = 0, val from: Int = 0, val msgs: List<PaneMessage> = emptyList(), val earlier: Long = 0
)
@Serializable
data class SessionTranscript(val messages: List<PaneMessage> = emptyList(), val earlier: Long = 0)

interface RecentSessionsSource {
    suspend fun external(): List<ExternalSession>
    suspend fun history(): List<HistorySession>
    suspend fun transcript(item: RecentSession, before: Long = 0): SessionTranscript
}

data class RecentSessionsState(
    val cache: RecentSessionsCache = RecentSessionsCache(),
    val loading: Boolean = false, val error: String = ""
)
data class RecentDetailState(
    val item: RecentSession? = null, val messages: List<PaneMessage> = emptyList(),
    val earlier: Long = 0, val loading: Boolean = false, val loadingEarlier: Boolean = false,
    val error: String = ""
)

/** Independent of main chat sync: failed sources retain their last good cache. */
class RecentSessionsStore(
    private val source: RecentSessionsSource,
    initial: RecentSessionsCache = RecentSessionsCache(),
    private val save: (RecentSessionsCache) -> Unit = {}
) {
    private val mutableState = MutableStateFlow(RecentSessionsState(initial))
    val state = mutableState.asStateFlow()
    private val mutableDetail = MutableStateFlow(RecentDetailState())
    val detail = mutableDetail.asStateFlow()
    private val refreshMutex = Mutex()
    private val generation = AtomicLong()
    private val detailRequest = AtomicLong()

    fun reset() {
        generation.incrementAndGet()
        closeDetail()
        mutableState.value = RecentSessionsState()
    }

    suspend fun refresh() {
        if (!refreshMutex.tryLock()) return
        val gen = generation.get()
        mutableState.update { it.copy(loading = true, error = "") }
        try {
            coroutineScope {
                val ext = async { safely { source.external() } }
                val hist = async { safely { source.history() } }
                val e = ext.await()
                val h = hist.await()
                if (gen != generation.get()) return@coroutineScope
                val cache = RecentSessionsCache(e.getOrNull() ?: state.value.cache.external,
                    h.getOrNull() ?: state.value.cache.history)
                val error = if (e.isFailure || h.isFailure) "部分最近会话未能更新，请重试" else ""
                mutableState.value = RecentSessionsState(cache, error = error)
                // A cache failure must not turn a successful network response into a chat error.
                runCatching { save(cache) }
            }
        } finally {
            if (gen == generation.get()) mutableState.update { it.copy(loading = false) }
            refreshMutex.unlock()
        }
    }

    fun closeDetail() {
        detailRequest.incrementAndGet()
        mutableDetail.value = RecentDetailState()
    }

    suspend fun open(item: RecentSession) {
        val request = detailRequest.incrementAndGet()
        val same = detail.value.item?.key == item.key
        mutableDetail.value = if (same) detail.value.copy(loading = true, loadingEarlier = false, error = "")
            else RecentDetailState(item = item, loading = true)
        try {
            val transcript = source.transcript(item)
            if (request == detailRequest.get()) mutableDetail.value = RecentDetailState(item, transcript.messages, transcript.earlier)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (request == detailRequest.get()) mutableDetail.update {
                it.copy(error = e.message ?: "读取会话失败，请重试")
            }
        } finally {
            if (request == detailRequest.get()) mutableDetail.update { it.copy(loading = false) }
        }
    }

    suspend fun loadEarlier() {
        val current = detail.value
        val item = current.item ?: return
        if (current.loading || current.loadingEarlier || current.earlier <= 0) return
        val request = detailRequest.get()
        mutableDetail.update { it.copy(loadingEarlier = true, error = "") }
        try {
            val page = source.transcript(item, current.earlier)
            if (request == detailRequest.get()) mutableDetail.update {
                it.copy(messages = page.messages + it.messages, earlier = page.earlier)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (request == detailRequest.get()) mutableDetail.update { it.copy(error = e.message ?: "读取更早消息失败，请重试") }
        } finally {
            if (request == detailRequest.get()) mutableDetail.update { it.copy(loadingEarlier = false) }
        }
    }

    private suspend fun <T> safely(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}
