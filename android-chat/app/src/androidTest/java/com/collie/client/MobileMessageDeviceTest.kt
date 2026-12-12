package com.collie.client

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.collie.client.data.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** Production Activity + Repository + SQLite + authenticated HTTP/SSE, isolated from the live Hub. */
@RunWith(AndroidJUnit4::class)
class MobileMessageDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private lateinit var server: MockWebServer
    private lateinit var repo: CollieRepository
    private val paths = CopyOnWriteArrayList<String>()
    private val json = Json { encodeDefaults = true }
    @get:Rule val testName = org.junit.rules.TestName()
    @Volatile private var latest = ChatEntry(id="e601", text="最新消息 601 已收到")

    @Before fun setup() {
        val earlierScenario = testName.methodName.startsWith("loadedEarlier")
        latest = if (earlierScenario) ChatEntry(id="e1001",text="最新消息 1001 已收到") else ChatEntry(id="e601",text="最新消息 601 已收到")
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                paths.add(path)
                if (request.getHeader("Authorization") != "Bearer isolated-mobile-test") return MockResponse().setResponseCode(401)
                val body = when (path) {
                    "/api/events" -> return MockResponse().setHeader("Content-Type", "text/event-stream")
                        .setBody("event: super\ndata: ${json.encodeToString(SuperView(entries=listOf(latest),earlier=earlierScenario && !paths.contains("/api/super/earlier")))}\n\n: ping\n\n")
                    "/api/mobile/sync" -> json.encodeToString(MobileSyncResponse(ok=true, latestN=latest.seqNum, entries=listOf(latest)))
                    "/api/super/earlier" -> json.encodeToString(EarlierResponse(entries=(1..200).map { ChatEntry(id="e$it",text="更早历史 $it") }))
                    "/api/mobile/threads" -> "{\"threads\":[]}"
                    "/api/external" -> "{\"sessions\":[]}"
                    "/api/history" -> "{\"sessions\":[]}"
                    else -> "{\"ok\":true}"
                }
                return MockResponse().setHeader("Content-Type","application/json").setBody(body)
            }
        }
        server.start()
        val fixtureUrl = server.url("/").toString()
        compose.runOnIdle {
            repo = (compose.activity.application as CollieApp).repository
            repo.disconnectAndClear()
            repo.cacheDb.saveSuperSnapshot(SuperView(earlier=earlierScenario, entries=(if (earlierScenario) 201..1000 else 1..600).map { ChatEntry(id="e$it",text="历史缓存 $it") }))
            repo.prefs.save(ServerConfig(primaryUrl=fixtureUrl,token="isolated-mobile-test",hubName="独立消息回归"))
            repo.startLiveSync()
        }
    }

    @After fun teardown() {
        if (InstrumentationRegistry.getArguments().getString("preserveFixture") != "true") {
            compose.runOnIdle { repo.disconnectAndClear() }
        }
        server.close()
    }

    @Test fun mainChatDisplaysNewMessageAfter600CachedEntries() {
        compose.waitUntil(20000) {
            paths.contains("/api/events") && repo.cacheDb.loadInitialSnapshot().latestSeq >= 601
        }
        repo.cacheDb.readableDatabase.rawQuery("SELECT MAX(seq) FROM cached_entries", null).use {
            assertTrue(it.moveToFirst()); assertEquals(601L,it.getLong(0))
        }
        compose.waitForIdle()
        val phase=InstrumentationRegistry.getArguments().getString("evidencePhase") ?: "probe"
        val dir=File(compose.activity.getExternalFilesDir(null),"mobile-msg/$phase").apply { mkdirs() }
        val bitmap=InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()!!
        File(dir,"main-chat.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
        File(dir,"metadata.txt").writeText("db_max=601\nui_tail=${repo.state.value.entries.lastOrNull()?.id}\nui_count=${repo.state.value.entries.size}\nrequests=${paths.distinct().joinToString(",")}\n")
        assertEquals("SSE/sync persisted e601 but main-chat state omitted it", "e601", repo.state.value.entries.lastOrNull()?.id)
        compose.waitUntil(5000) { compose.onAllNodesWithText(latest.text).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(latest.text).assertIsDisplayed()
    }

    private fun mainList() = compose.onNode(hasScrollToIndexAction() and SemanticsMatcher("onscreen main list") { it.boundsInRoot.left >= 0f })

    @Test fun loadedEarlierHistoryStaysVisibleWhileNewSseMessagesArrive() {
        compose.waitUntil(20000) { repo.state.value.entries.lastOrNull()?.id == "e1001" }
        compose.waitUntil(10000) { repo.state.value.hasEarlier }
        mainList().performScrollToIndex(0)
        compose.onNodeWithText("↑ 加载更早聊天记录").performClick()
        compose.waitUntil(10000) { !repo.state.value.loadingEarlier && repo.state.value.entries.firstOrNull()?.id == "e1" }
        assertTrue(paths.contains("/api/super/earlier"))
        assertEquals(1001,repo.state.value.entries.size)
        mainList().performScrollToNode(hasText("更早历史 1"))
        compose.onNodeWithText("更早历史 1").assertIsDisplayed()
        latest=ChatEntry(id="e1002",text="翻历史后新消息 1002")
        compose.waitUntil(15000) { repo.state.value.entries.lastOrNull()?.id == "e1002" }
        assertEquals("e1",repo.state.value.entries.first().id)
        assertEquals(1002,repo.state.value.entries.size)
        mainList().performScrollToNode(hasText(latest.text))
        compose.onNodeWithText(latest.text).assertIsDisplayed()
        val phase=InstrumentationRegistry.getArguments().getString("evidencePhase") ?: "probe"
        val dir=File(compose.activity.getExternalFilesDir(null),"mobile-msg/$phase").apply { mkdirs() }
        val bitmap=InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()!!
        File(dir,"history-and-new-message.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
        File(dir,"history-metadata.txt").writeText("ui_first=${repo.state.value.entries.first().id}\nui_tail=${repo.state.value.entries.last().id}\nui_count=${repo.state.value.entries.size}\nrequests=${paths.distinct().joinToString(",")}\n")
    }
}
