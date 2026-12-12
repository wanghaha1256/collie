package com.collie.client

import com.collie.client.data.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class RecentSessionsApiTest {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private fun row(historical: Boolean) = RecentSession("agy:a@远端", historical, "测试", "Antigravity CLI", "", "agy", "s 1", "/tmp/中文项目", "node-1")

    @Test fun listRequestsUseAuthenticatedExistingEndpoints() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"sessions":[{"id":"x1","app":"Codex 桌面版"}]}"""))
            server.enqueue(MockResponse().setBody("""{"sessions":[{"id":"h1","ended":"2026-11-29T00:00:00Z"}]}"""))
            val cfg = ServerConfig(primaryUrl = server.url("/").toString(), token = "test-token")
            val client = CollieApiClient(json)
            assertEquals("x1", client.fetchExternalSessions(cfg).single().id)
            assertEquals("h1", client.fetchHistorySessions(cfg).single().id)
            val first = server.takeRequest()
            assertEquals("/api/external", first.path)
            assertEquals("Bearer test-token", first.getHeader("Authorization"))
            assertEquals("/api/history", server.takeRequest().path)
        }
    }

    @Test fun snapshotParsesMsgsAndEarlierUsesMessages() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"base":9,"from":9,"msgs":[{"kind":"assistant","text":"外部记录"}],"earlier":256}"""))
            server.enqueue(MockResponse().setBody("""{"messages":[{"kind":"user","text":"更早"}],"earlier":0}"""))
            val cfg = ServerConfig(primaryUrl = server.url("/").toString(), token = "test-token")
            val client = CollieApiClient(json)
            assertEquals("外部记录", client.fetchRecentTranscript(cfg, row(false)).messages.single().text)
            val first = server.takeRequest().requestUrl!!
            assertEquals(listOf("api", "external", "agy:a@远端", "snapshot"), first.pathSegments)
            assertEquals("更早", client.fetchRecentTranscript(cfg, row(false), 256).messages.single().text)
            val second = server.takeRequest().requestUrl!!
            assertEquals("earlier", second.pathSegments.last())
            assertEquals("256", second.queryParameter("before"))
        }
    }

    @Test fun historyCarriesMachineSessionCwdAndPagination() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"messages":[],"earlier":0}"""))
            val cfg = ServerConfig(primaryUrl = server.url("/").toString(), token = "test-token")
            CollieApiClient(json).fetchRecentTranscript(cfg, row(true), 512)
            val req = server.takeRequest().requestUrl!!
            assertEquals("/api/transcript", req.encodedPath)
            assertEquals("s 1", req.queryParameter("session"))
            assertEquals("/tmp/中文项目", req.queryParameter("cwd"))
            assertEquals("node-1", req.queryParameter("machine"))
            assertEquals("512", req.queryParameter("before"))
        }
    }

    @Test fun httpFailurePropagatesToIndependentRecentState() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":"会话记录已移除"}"""))
            val cfg = ServerConfig(primaryUrl = server.url("/").toString(), token = "test-token")
            val error = runCatching { CollieApiClient(json).fetchRecentTranscript(cfg, row(false)) }.exceptionOrNull()
            assertNotNull(error)
            assertTrue(error!!.message.orEmpty().contains("会话记录已移除"))
        }
    }
}
