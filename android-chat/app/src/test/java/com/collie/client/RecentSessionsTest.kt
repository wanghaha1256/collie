package com.collie.client

import com.collie.client.data.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RecentSessionsTest {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val old = "2026-11-28T00:00:00Z"
    private val newer = "2026-11-29T00:00:00.123456789Z"
    private fun ext(id: String, time: String = old) = ExternalSession(id = id, kind = "agy", title = id, updated = time)
    private fun history(id: String, time: String = old) = HistorySession(id = id, kind = "codex", title = id, ended = time)
    private fun item(id: String = "a") = mergeRecentSessions(RecentSessionsCache(external = listOf(ext(id)))).single()

    @Test fun parseRealExternalAndHistoryShapesAndCacheRoundTrip() {
        val e = json.decodeFromString<ExternalSessionsResponse>("""{"sessions":[{"id":"agy-desktop-1","kind":"agy","app":"Antigravity 桌面版","title":"测试","updated":"$newer","live":false,"can_send":true}]}""")
        val h = json.decodeFromString<HistorySessionsResponse>("""{"sessions":[{"id":"h1","kind":"codex","session":"s1","ended":"$old","subscribers":["collie"]}]}""")
        val cache = RecentSessionsCache(e.sessions, h.sessions)
        assertEquals(cache, json.decodeFromString<RecentSessionsCache>(json.encodeToString(cache)))
        assertEquals("Antigravity 桌面版", mergeRecentSessions(cache).first().source)
        assertTrue(json.decodeFromString<ExternalSessionsResponse>("""{"sessions":null}""").sessions.isEmpty())
    }

    @Test fun parsesPatchMsgsRatherThanMessagesAndPreservesToolFields() {
        val patch = json.decodeFromString<ExternalTranscriptSnapshot>("""{"base":230,"from":230,"msgs":[{"kind":"tool","name":"read","input":"a","output":"b","error":true,"subagent":{"role":"check"}}],"earlier":12345678901}""")
        assertEquals(230, patch.base)
        assertEquals(12345678901L, patch.earlier)
        assertEquals("b", patch.msgs.single().output)
        assertTrue(patch.msgs.single().error)
        assertEquals("check", patch.msgs.single().subagent?.role)
        assertEquals("hello", json.decodeFromString<SessionTranscript>("""{"messages":[{"kind":"assistant","text":"hello"}],"earlier":9}""").messages.single().text)
    }

    @Test fun filtersBusyAndOwnSessionsButKeepsLiveIdleAndUnknown() {
        val all = listOf("working", "waiting", "starting", "blocked", "idle", "unknown", "")
            .map { ext(it).copy(id = "status:$it", live = true, status = it) } +
            ext("own").copy(session = "owned-session", kind = "codex")
        val cache = RecentSessionsCache(all, listOf(history("worker").copy(name = "worker"), history("router").copy(name = "collie"), history("manual")))
        val workers = listOf(WorkerItem(name = "worker", kind = "codex", session = "owned-session", ended = true))
        assertEquals(setOf("status:idle", "status:unknown", "manual"), mergeRecentSessions(cache, workers).map { it.id }.toSet())
    }

    @Test fun agyCliDedupUsesMachineAndSessionAndRowsSortNewestFirst() {
        val cli = ext("cli", newer).copy(app = "Antigravity CLI", session = "s", machine = "m1")
        val duplicate = HistorySession(id = "duplicate", kind = "agy", session = "s", machine = "m1", ended = old)
        val otherMachine = duplicate.copy(id = "other", machine = "m2")
        val result = mergeRecentSessions(RecentSessionsCache(listOf(cli, cli, ext("bad-time").copy(updated = "bad")), listOf(duplicate, otherMachine)))
        assertEquals(listOf("cli", "other", "bad-time"), result.map { it.id })
    }

    @Test fun emptyAndFallbackNamesAndRelativeTimes() {
        assertTrue(mergeRecentSessions(RecentSessionsCache()).isEmpty())
        val session = ext("folder").copy(title = "", cwd = "/tmp/中文项目/")
        assertEquals("中文项目", mergeRecentSessions(RecentSessionsCache(listOf(session))).single().title)
        assertEquals("刚刚", recentRelativeTime(newer, sessionTime(newer)))
        assertEquals("2 小时前", recentRelativeTime(old, sessionTime(old) + 7_200_000))
        assertEquals("时间未知", recentRelativeTime("invalid"))
    }

    private class FakeSource : RecentSessionsSource {
        var external: suspend () -> List<ExternalSession> = { emptyList() }
        var history: suspend () -> List<HistorySession> = { emptyList() }
        var detail: suspend (RecentSession, Long) -> SessionTranscript = { _, _ -> SessionTranscript() }
        override suspend fun external() = external.invoke()
        override suspend fun history() = history.invoke()
        override suspend fun transcript(item: RecentSession, before: Long) = detail(item, before)
    }

    @Test fun partialFailureRetainsCachedSourceAndRetryClearsError() = runTest {
        val source = FakeSource()
        val initial = RecentSessionsCache(listOf(ext("cached")), listOf(history("old-history")))
        var saved: RecentSessionsCache? = null
        val store = RecentSessionsStore(source, initial) { saved = it }
        source.external = { error("offline") }
        source.history = { listOf(history("new-history")) }
        store.refresh()
        assertEquals("cached", store.state.value.cache.external.single().id)
        assertEquals("new-history", saved?.history?.single()?.id)
        assertTrue(store.state.value.error.isNotBlank())
        assertFalse(store.state.value.loading)
        source.external = { emptyList() }
        store.refresh()
        assertTrue(store.state.value.cache.external.isEmpty())
        assertEquals("", store.state.value.error)
    }

    @Test fun refreshExposesLoadingAndCoalescesConcurrentRequests() = runTest {
        val gate = CompletableDeferred<List<ExternalSession>>()
        val source = FakeSource()
        var calls = 0
        source.external = { calls++; gate.await() }
        val store = RecentSessionsStore(source)
        val job = launch { store.refresh() }
        runCurrent()
        assertTrue(store.state.value.loading)
        store.refresh()
        gate.complete(listOf(ext("a")))
        job.join()
        assertEquals(1, calls)
        assertFalse(store.state.value.loading)
    }

    @Test fun detailLoadingFailureRetryAndRefreshKeepsMessages() = runTest {
        val source = FakeSource()
        val gate = CompletableDeferred<SessionTranscript>()
        source.detail = { _, _ -> gate.await() }
        val store = RecentSessionsStore(source)
        val job = launch { store.open(item()) }
        runCurrent()
        assertTrue(store.detail.value.loading)
        gate.completeExceptionally(IllegalStateException("not found"))
        job.join()
        assertEquals("not found", store.detail.value.error)
        assertFalse(store.detail.value.loading)
        source.detail = { _, _ -> SessionTranscript(listOf(PaneMessage(kind = "user", text = "hello")), 80) }
        store.open(item())
        assertEquals("hello", store.detail.value.messages.single().text)
        source.detail = { _, _ -> error("offline") }
        store.open(item())
        assertEquals("hello", store.detail.value.messages.single().text)
        assertEquals("offline", store.detail.value.error)
    }

    @Test fun lateDetailDoesNotOverwriteAnotherSelectionOrClosedScreen() = runTest {
        val gate = CompletableDeferred<SessionTranscript>()
        val source = FakeSource()
        source.detail = { row, _ -> if (row.id == "a") gate.await() else SessionTranscript(listOf(PaneMessage(text = "b"))) }
        val store = RecentSessionsStore(source)
        val job = launch { store.open(item("a")) }
        runCurrent()
        store.open(item("b"))
        gate.complete(SessionTranscript(listOf(PaneMessage(text = "a"))))
        job.join()
        assertEquals("b", store.detail.value.messages.single().text)
        store.closeDetail()
        assertNull(store.detail.value.item)
    }

    @Test fun earlierPagePrependsAndUsesCursor() = runTest {
        val source = FakeSource()
        source.detail = { _, before -> if (before == 0L) SessionTranscript(listOf(PaneMessage(text = "latest")), 99)
            else { assertEquals(99L, before); SessionTranscript(listOf(PaneMessage(text = "older"))) } }
        val store = RecentSessionsStore(source)
        store.open(item())
        store.loadEarlier()
        assertEquals(listOf("older", "latest"), store.detail.value.messages.map { it.text })
        assertEquals(0L, store.detail.value.earlier)
    }

    @Test fun resetRejectsOldAccountResponsesAndDoesNotPersistThem() = runTest {
        val gate = CompletableDeferred<List<ExternalSession>>()
        val source = FakeSource().apply { external = { gate.await() } }
        var saved = false
        val store = RecentSessionsStore(source, save = { saved = true })
        val job = launch { store.refresh() }
        runCurrent()
        store.reset()
        gate.complete(listOf(ext("old-account")))
        job.join()
        assertTrue(store.state.value.cache.external.isEmpty())
        assertFalse(saved)
    }
}
