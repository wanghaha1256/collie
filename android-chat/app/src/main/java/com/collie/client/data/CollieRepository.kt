package com.collie.client.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

data class AppUiState(
    val config: ServerConfig = ServerConfig(),
    val connectionState: ConnectionState = ConnectionState.UNPAIRED,
    val statusBanner: String = "",
    val activeThread: String = "chat:main",
    val entries: List<ChatEntry> = emptyList(),
    val hasEarlier: Boolean = false,
    val loadingEarlier: Boolean = false,
    val pending: List<PendingItem> = emptyList(),
    val pinned: List<PinnedItem> = emptyList(),
    val workers: List<WorkerItem> = emptyList(),
    val agents: List<AgentPaneItem> = emptyList(),
    val machines: List<MachineItem> = emptyList(),
    val threads: List<MobileThreadItem> = emptyList(),
    val router: RouterView = RouterView(),
    val relay: RelayStatusView? = null,
    val lastReadEntryId: String = "",
    val outbox: List<OutboxItem> = emptyList(),
    val scrollToEntryId: String? = null
)

class CollieRepository(private val appContext: Context) {
    val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
        isLenient = true
    }

    val prefs = ServerPrefs(appContext)
    val cacheDb = LocalCacheDb(appContext, json)
    val api = CollieApiClient(json)

    val recentSessions = RecentSessionsStore(
        source = object : RecentSessionsSource {
            override suspend fun external() = api.fetchExternalSessions(prefs.load())
            override suspend fun history() = api.fetchHistorySessions(prefs.load())
            override suspend fun transcript(item: RecentSession, before: Long) =
                api.fetchRecentTranscript(prefs.load(), item, before)
        },
        initial = cacheDb.loadRecentSessions(),
        save = cacheDb::saveRecentSessions
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val outboxMutex = Mutex()
    private var sseJob: Job? = null
    private var seenJob: Job? = null
    private var recentJob: Job? = null

    @Volatile
    private var isForeground: Boolean = true

    private val _state = MutableStateFlow(AppUiState())
    val state: StateFlow<AppUiState> = _state.asStateFlow()

    init {
        val cfg = prefs.load()
        val snap = cacheDb.loadInitialSnapshot("chat:main")
        _state.value = AppUiState(
            config = cfg,
            connectionState = if (cfg.isPaired) ConnectionState.CONNECTING else ConnectionState.UNPAIRED,
            entries = snap.entries,
            pending = snap.pending,
            pinned = snap.pinned,
            workers = snap.workers,
            agents = snap.agents,
            machines = snap.machines,
            threads = snap.threads,
            router = snap.router,
            relay = snap.relay,
            lastReadEntryId = snap.lastReadEntryId,
            outbox = snap.outbox
        )
        if (cfg.isPaired) {
            startLiveSync()
        }
    }

    fun onForegroundChanged(inForeground: Boolean) {
        isForeground = inForeground
        if (inForeground && _state.value.config.isPaired) {
            refreshRecentSessions()
            scope.launch {
                syncDeltaQuietly()
                flushOutbox()
            }
            startSeenHeartbeat()
        } else {
            seenJob?.cancel()
            seenJob = null
        }
    }

    private fun startSeenHeartbeat() {
        seenJob?.cancel()
        seenJob = scope.launch {
            while (isActive && isForeground) {
                val cfg = _state.value.config
                if (cfg.isPaired) {
                    runCatching { api.reportSeen(cfg) }
                }
                delay(25_000L)
            }
        }
    }

    fun startLiveSync() {
        sseJob?.cancel()
        val cfg = prefs.load()
        if (!cfg.isPaired) {
            _state.update { it.copy(config = cfg, connectionState = ConnectionState.UNPAIRED) }
            return
        }
        _state.update { it.copy(config = cfg, connectionState = ConnectionState.CONNECTING, statusBanner = "") }
        startSeenHeartbeat()
        refreshRecentSessions()

        sseJob = scope.launch {
            // Immediate initial bootstrap / delta catch-up
            initialCatchUp(cfg)
            flushOutbox()

            var backoffMs = 1_200L
            while (isActive) {
                val curCfg = prefs.load()
                if (!curCfg.isPaired) break
                val startMs = System.currentTimeMillis()
                try {
                    api.streamEvents(
                        cfg = curCfg,
                        onConnected = { isLan ->
                            backoffMs = 1_200L
                            _state.update {
                                it.copy(
                                    connectionState = if (isLan) ConnectionState.CONNECTED_LAN else ConnectionState.CONNECTED_RELAY,
                                    statusBanner = ""
                                )
                            }
                            scope.launch {
                                syncDeltaQuietly()
                                flushOutbox()
                            }
                        },
                        onSuperEvent = { sv ->
                            cacheDb.saveSuperSnapshot(sv)
                            reconcileOutboxWithEntries(sv.entries)
                            val curThread = _state.value.activeThread
                            val visibleEntries = if (curThread == "chat:main") {
                                cacheDb.queryEntriesForThread("chat:main")
                            } else {
                                _state.value.entries
                            }
                            _state.update {
                                it.copy(
                                    entries = visibleEntries,
                                    hasEarlier = if (curThread == "chat:main") sv.earlier || it.hasEarlier else it.hasEarlier,
                                    pending = sv.pending,
                                    pinned = sv.pinned,
                                    workers = sv.workers,
                                    router = sv.router,
                                    relay = sv.relay ?: it.relay,
                                    lastReadEntryId = sv.lastReadEntryId,
                                    outbox = cacheDb.listOutbox()
                                )
                            }
                        },
                        onStateEvent = { ps ->
                            _state.update {
                                it.copy(
                                    agents = ps.agents,
                                    machines = ps.machines
                                )
                            }
                        }
                    )
                } catch (e: UnauthorizedTokenException) {
                    _state.update {
                        it.copy(
                            connectionState = ConnectionState.OFFLINE,
                            statusBanner = e.message ?: "访问令牌已失效，请重新配对"
                        )
                    }
                    delay(10_000L)
                } catch (e: RelayHubSleepingException) {
                    _state.update {
                        it.copy(
                            connectionState = ConnectionState.HUB_SLEEPING_ON_RELAY,
                            statusBanner = "跳板机已连通 · 本地主力电脑休眠中（发出的消息将排队，电脑唤醒自动送达）"
                        )
                    }
                } catch (_: Exception) {
                    _state.update {
                        it.copy(
                            connectionState = ConnectionState.OFFLINE,
                            statusBanner = "网络重连中 · 离线消息已自动保护"
                        )
                    }
                }

                if (System.currentTimeMillis() - startMs > 30_000L) {
                    backoffMs = 1_200L
                }
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(15_000L)
            }
        }
    }

    private suspend fun initialCatchUp(cfg: ServerConfig) {
        try {
            val snap = cacheDb.loadInitialSnapshot("chat:main")
            if (snap.latestSeq == 0L || snap.entries.isEmpty()) {
                val boot = api.fetchBootstrap(cfg, forceEndpointProbe = true)
                prefs.updateHubName(boot.hubName)
                cacheDb.saveSuperSnapshot(boot.superView, boot.state, boot.threads)
                reconcileOutboxWithEntries(boot.superView.entries)
                val refreshedCfg = prefs.load()
                _state.update {
                    it.copy(
                        config = refreshedCfg,
                        connectionState = if (api.activeEndpointIsLan) ConnectionState.CONNECTED_LAN else ConnectionState.CONNECTED_RELAY,
                        statusBanner = "",
                        entries = if (it.activeThread == "chat:main") cacheDb.queryEntriesForThread("chat:main") else it.entries,
                        hasEarlier = boot.superView.earlier,
                        pending = boot.superView.pending,
                        pinned = boot.superView.pinned,
                        workers = boot.superView.workers,
                        agents = boot.state.agents,
                        machines = boot.state.machines,
                        threads = boot.threads,
                        router = boot.superView.router,
                        relay = boot.relay ?: boot.superView.relay,
                        lastReadEntryId = boot.superView.lastReadEntryId,
                        outbox = cacheDb.listOutbox()
                    )
                }
            } else {
                syncDeltaQuietly()
            }
        } catch (e: RelayHubSleepingException) {
            _state.update {
                it.copy(
                    connectionState = ConnectionState.HUB_SLEEPING_ON_RELAY,
                    statusBanner = "跳板机已连通 · 本地主力电脑休眠中（发出的消息将排队，电脑唤醒自动送达）"
                )
            }
        } catch (_: Exception) {
            // Keep cached UI intact
        }
    }

    suspend fun syncDeltaQuietly() {
        val cfg = _state.value.config
        if (!cfg.isPaired) return
        val curSnap = cacheDb.loadInitialSnapshot("chat:main")
        runCatching {
            val delta = api.fetchDeltaSync(cfg, curSnap.latestSeq, "chat:main")
            cacheDb.applyDeltaSync(delta)
            reconcileOutboxWithEntries(delta.entries)
            val threads = runCatching { api.fetchThreads(cfg) }.getOrNull()
            val curThread = _state.value.activeThread
            val updatedEntries = if (curThread == "chat:main") {
                cacheDb.queryEntriesForThread("chat:main")
            } else {
                api.fetchThreadDetail(cfg, curThread).also {
                    cacheDb.saveEntriesBatch(curThread, it.entries)
                }.entries
            }
            _state.update {
                it.copy(
                    entries = updatedEntries,
                    pending = delta.pending,
                    pinned = delta.pinned,
                    workers = delta.workers,
                    agents = delta.agents,
                    machines = delta.machines,
                    threads = threads ?: it.threads,
                    router = delta.router,
                    relay = delta.relay ?: it.relay,
                    lastReadEntryId = delta.lastReadEntryId,
                    outbox = cacheDb.listOutbox()
                )
            }
        }
    }

    suspend fun pairAndConnect(
        primaryUrl: String,
        lanUrl: String,
        pairCodeOrToken: String,
        isDirectToken: Boolean,
        deviceName: String,
        allowInsecureTls: Boolean
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val normPrimary = ServerPrefs.normalizeUrl(primaryUrl)
            if (normPrimary.isBlank()) error("请填写跳板机或 Hub 地址")
            val token = if (isDirectToken) {
                pairCodeOrToken.trim()
            } else {
                if (pairCodeOrToken.isBlank()) error("请填写配对码或粘贴完整配对链接")
                api.pairDevice(normPrimary, pairCodeOrToken, deviceName, allowInsecureTls).second
            }
            val newCfg = ServerConfig(
                primaryUrl = normPrimary,
                lanUrl = ServerPrefs.normalizeUrl(lanUrl),
                token = token,
                deviceName = deviceName,
                allowInsecureTls = allowInsecureTls
            )
            val boot = api.fetchBootstrap(newCfg, forceEndpointProbe = true)
            val savedCfg = newCfg.copy(hubName = boot.hubName.ifBlank { "Collie Hub" })
            prefs.save(savedCfg)
            recentJob?.cancel()
            recentSessions.reset()
            cacheDb.clearAll()
            cacheDb.saveSuperSnapshot(boot.superView, boot.state, boot.threads)
            _state.update {
                it.copy(
                    config = savedCfg,
                    activeThread = "chat:main",
                    entries = cacheDb.queryEntriesForThread("chat:main"),
                    hasEarlier = boot.superView.earlier,
                    pending = boot.superView.pending,
                    pinned = boot.superView.pinned,
                    workers = boot.superView.workers,
                    agents = boot.state.agents,
                    machines = boot.state.machines,
                    threads = boot.threads,
                    router = boot.superView.router,
                    relay = boot.relay ?: boot.superView.relay,
                    lastReadEntryId = boot.superView.lastReadEntryId,
                    outbox = emptyList()
                )
            }
            startLiveSync()
        }
    }

    fun disconnectAndClear() {
        sseJob?.cancel()
        seenJob?.cancel()
        recentJob?.cancel()
        recentSessions.reset()
        prefs.clear()
        cacheDb.clearAll()
        _state.value = AppUiState(config = prefs.load(), connectionState = ConnectionState.UNPAIRED)
    }

    fun refreshRecentSessions() {
        if (!prefs.load().isPaired || recentJob?.isActive == true) return
        recentJob = scope.launch { recentSessions.refresh() }
    }

    fun updateEndpoints(primaryUrl: String, lanUrl: String, allowInsecureTls: Boolean) {
        val cur = prefs.load()
        val updated = cur.copy(
            primaryUrl = ServerPrefs.normalizeUrl(primaryUrl),
            lanUrl = ServerPrefs.normalizeUrl(lanUrl),
            allowInsecureTls = allowInsecureTls
        )
        prefs.save(updated)
        startLiveSync()
    }

    fun selectThread(threadId: String, targetEntryId: String? = null) {
        val norm = threadId.ifBlank { "chat:main" }
        val cached = cacheDb.queryEntriesForThread(norm)
        _state.update {
            it.copy(
                activeThread = norm,
                entries = cached,
                scrollToEntryId = targetEntryId
            )
        }
        scope.launch {
            val cfg = _state.value.config
            if (!cfg.isPaired) return@launch
            if (norm == "chat:main") {
                syncDeltaQuietly()
            } else {
                runCatching {
                    val detail = api.fetchThreadDetail(cfg, norm)
                    cacheDb.saveEntriesBatch(norm, detail.entries)
                    _state.update { st ->
                        if (st.activeThread == norm) st.copy(entries = detail.entries) else st
                    }
                }
            }
        }
    }

    fun clearScrollTarget() {
        _state.update { it.copy(scrollToEntryId = null) }
    }

    fun requestScrollTo(entryId: String) {
        _state.update { it.copy(scrollToEntryId = entryId) }
    }

    fun loadEarlierMessages() {
        val cur = _state.value
        if (cur.loadingEarlier || cur.entries.isEmpty() || cur.activeThread != "chat:main") return
        val oldestId = cur.entries.first().id
        _state.update { it.copy(loadingEarlier = true) }
        scope.launch {
            runCatching {
                val res = api.fetchEarlier(cur.config, oldestId)
                if (res.entries.isNotEmpty()) {
                    cacheDb.saveEntriesBatch("chat:main", res.entries)
                }
                val merged = cacheDb.queryEntriesForThread("chat:main")
                _state.update {
                    it.copy(
                        entries = merged,
                        hasEarlier = res.more,
                        loadingEarlier = false
                    )
                }
            }.onFailure {
                _state.update { it.copy(loadingEarlier = false) }
            }
        }
    }

    fun enqueueMessage(
        text: String,
        reQuote: Quote? = null,
        isPick: Boolean = false,
        machine: String = "",
        kind: String = "",
        model: String = "",
        effort: String = "",
        uris: List<Uri> = emptyList()
    ) {
        scope.launch {
            val stagedAttachments = stageUrisToLocalCache(uris)
            val clientId = "and_" + UUID.randomUUID().toString().replace("-", "").take(20)
            val item = OutboxItem(
                clientMsgId = clientId,
                thread = "chat:main",
                text = text.trim(),
                reEntryId = reQuote?.entry.orEmpty(),
                reWho = reQuote?.who.orEmpty(),
                rePreview = reQuote?.text.orEmpty(),
                isPick = isPick,
                machine = machine,
                kind = kind,
                model = model,
                effort = effort,
                attachments = stagedAttachments,
                status = OutboxStatus.QUEUED
            )

            // Optimistically update picked decision card on screen right away!
            if (isPick && item.reEntryId.isNotBlank()) {
                val patched = _state.value.entries.map { e ->
                    if (e.id == item.reEntryId) {
                        val updated = e.copy(pick = DecisionPick(state = "picked", text = item.text))
                        cacheDb.updateSingleEntry(updated)
                        updated
                    } else e
                }
                val remainingPending = _state.value.pending.filterNot { it.id == item.reEntryId }
                _state.update { it.copy(entries = patched, pending = remainingPending) }
            }

            cacheDb.upsertOutbox(item)
            _state.update { it.copy(outbox = cacheDb.listOutbox()) }
            flushOutbox()
        }
    }

    fun retryOutboxItem(clientMsgId: String) {
        scope.launch {
            val cur = cacheDb.listOutbox().find { it.clientMsgId == clientMsgId } ?: return@launch
            cacheDb.upsertOutbox(cur.copy(status = OutboxStatus.QUEUED, errorText = ""))
            _state.update { it.copy(outbox = cacheDb.listOutbox()) }
            flushOutbox()
        }
    }

    fun cancelOutboxItem(clientMsgId: String) {
        scope.launch {
            val cur = cacheDb.listOutbox().find { it.clientMsgId == clientMsgId }
            cur?.attachments?.forEach { runCatching { File(it.localCachePath).delete() } }
            cacheDb.removeOutbox(clientMsgId)
            _state.update { it.copy(outbox = cacheDb.listOutbox()) }
        }
    }

    suspend fun flushOutbox() {
        val cfg = _state.value.config
        if (!cfg.isPaired) return
        outboxMutex.withLock {
            val queue = cacheDb.listOutbox()
            for (item in queue) {
                var working = item.copy(status = OutboxStatus.SENDING, errorText = "")
                cacheDb.upsertOutbox(working)
                _state.update { it.copy(outbox = cacheDb.listOutbox()) }

                try {
                    // 1. Upload any un-uploaded attachments first
                    val uploadedAttachments = working.attachments.map { att ->
                        if (att.uploadedRemotePath.isNotBlank()) {
                            att
                        } else {
                            val remotePath = api.uploadFile(
                                cfg = cfg,
                                fileName = att.name,
                                localFile = File(att.localCachePath),
                                mimeType = att.mimeType
                            )
                            att.copy(uploadedRemotePath = remotePath)
                        }
                    }
                    working = working.copy(attachments = uploadedAttachments)
                    cacheDb.upsertOutbox(working)

                    // 2. Build final text including uploaded file paths (matching Collie web composer format)
                    val finalText = buildString {
                        append(working.text)
                        if (uploadedAttachments.isNotEmpty()) {
                            if (isNotEmpty()) append("\n\n")
                            append("附件：\n")
                            uploadedAttachments.forEach { append("- ").append(it.uploadedRemotePath).append('\n') }
                        }
                    }.trim()

                    api.sendSay(
                        cfg = cfg,
                        text = finalText,
                        clientMsgId = working.clientMsgId,
                        reEntryId = working.reEntryId,
                        isPick = working.isPick,
                        machine = working.machine,
                        kind = working.kind,
                        model = working.model,
                        effort = working.effort
                    )

                    // Clean up staged temp files & outbox entry
                    uploadedAttachments.forEach { runCatching { File(it.localCachePath).delete() } }
                    cacheDb.removeOutbox(working.clientMsgId)
                    _state.update { it.copy(outbox = cacheDb.listOutbox()) }
                    syncDeltaQuietly()
                } catch (e: RelayHubSleepingException) {
                    // Keep as QUEUED waiting for local computer wakeup
                    cacheDb.upsertOutbox(working.copy(status = OutboxStatus.QUEUED, errorText = "等待本地电脑上线自动发送"))
                    _state.update {
                        it.copy(
                            connectionState = ConnectionState.HUB_SLEEPING_ON_RELAY,
                            outbox = cacheDb.listOutbox()
                        )
                    }
                    break
                } catch (e: Exception) {
                    cacheDb.upsertOutbox(
                        working.copy(
                            status = OutboxStatus.FAILED,
                            errorText = e.message ?: "发送失败，网络恢复后将自动重试"
                        )
                    )
                    _state.update { it.copy(outbox = cacheDb.listOutbox()) }
                    break
                }
            }
        }
    }

    private fun reconcileOutboxWithEntries(entries: List<ChatEntry>) {
        if (entries.isEmpty()) return
        val landedClientIds = entries.mapNotNull { it.clientMsgId.takeIf { id -> id.isNotBlank() } }.toSet()
        if (landedClientIds.isEmpty()) return
        for (cid in landedClientIds) {
            cacheDb.removeOutbox(cid)
        }
    }

    fun markReadUpTo(entryId: String) {
        val curReadSeq = _state.value.lastReadEntryId.dropWhile { it.isLetter() }.toLongOrNull() ?: 0L
        val newSeq = entryId.dropWhile { it.isLetter() }.toLongOrNull() ?: 0L
        if (newSeq <= curReadSeq) return
        _state.update { it.copy(lastReadEntryId = entryId) }
        scope.launch {
            runCatching { api.markRead(_state.value.config, entryId) }
        }
    }

    fun togglePin(entryId: String) {
        val currentlyPinned = _state.value.pinned.any { it.id == entryId }
        scope.launch {
            runCatching {
                api.togglePin(_state.value.config, entryId, !currentlyPinned)
                syncDeltaQuietly()
            }
        }
    }

    fun clapEntry(entryId: String) {
        val updated = _state.value.entries.map { e ->
            if (e.id == entryId) {
                val next = e.copy(claps = (e.claps + 1).coerceAtMost(50))
                cacheDb.updateSingleEntry(next)
                next
            } else e
        }
        _state.update { it.copy(entries = updated) }
        scope.launch {
            runCatching { api.clapEntry(_state.value.config, entryId, 1) }
        }
    }

    fun dismissPending(entryId: String) {
        val previous = _state.value
        val item = previous.pending.firstOrNull { it.id == entryId }
        _state.update { st -> st.copy(pending = st.pending.filterNot { it.id == entryId }) }
        scope.launch {
            runCatching {
                api.dismissEntry(previous.config, entryId)
                _state.update { st ->
                    st.copy(entries = st.entries.map { e ->
                        if (e.id == entryId && e.pick == null) {
                            e.copy(pick = DecisionPick(state = "dismissed")).also(cacheDb::updateSingleEntry)
                        } else e
                    })
                }
                syncDeltaQuietly()
            }.onFailure {
                _state.update { st ->
                    st.copy(
                        pending = if (item != null && st.pending.none { it.id == entryId })
                            (st.pending + item).sortedBy { it.at } else st.pending,
                        statusBanner = "删除待确认失败，请重试"
                    )
                }
            }
        }
    }

    fun stopWorker(workerName: String) {
        scope.launch {
            runCatching {
                api.stopWorker(_state.value.config, workerName)
                syncDeltaQuietly()
            }
        }
    }

    private fun stageUrisToLocalCache(uris: List<Uri>): List<OutboxAttachment> {
        if (uris.isEmpty()) return emptyList()
        val dir = File(appContext.cacheDir, "staged_uploads").apply { mkdirs() }
        val cr = appContext.contentResolver
        return uris.mapNotNull { uri ->
            runCatching {
                var displayName = "upload_${System.currentTimeMillis()}"
                cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0 && !c.isNull(idx)) {
                            displayName = c.getString(idx)
                        }
                    }
                }
                val mime = cr.getType(uri) ?: "application/octet-stream"
                val dest = File(dir, "${UUID.randomUUID().toString().take(8)}_$displayName")
                cr.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                } ?: return@runCatching null
                OutboxAttachment(
                    name = displayName,
                    localCachePath = dest.absolutePath,
                    mimeType = mime
                )
            }.getOrNull()
        }
    }
}
