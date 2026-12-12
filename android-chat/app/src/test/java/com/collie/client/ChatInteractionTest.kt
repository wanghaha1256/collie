package com.collie.client

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import java.io.File
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.collie.client.data.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Before
import org.junit.After
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.Dispatcher
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Exercises the production Activity/ChatScreen, with local state and no live Hub. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = CollieApp::class, qualifiers = "w400dp-h850dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatInteractionTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private lateinit var repository: CollieRepository
    private lateinit var state: MutableStateFlow<AppUiState>
    private lateinit var server: MockWebServer
    private val terminalCount = AtomicInteger(30)
    private val pendingMode = java.util.concurrent.atomic.AtomicBoolean(false)
    private val dismissFailure = java.util.concurrent.atomic.AtomicBoolean(false)
    private val chatRequests = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val dismissRequests = java.util.concurrent.CopyOnWriteArrayList<String>()

    @Before fun seedOfflineChat() {
        // Use a static fixture for UI idling; real animated byte decoding is covered separately.
        val bitmap = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.RED)
        val previewBytes = java.io.ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        bitmap.recycle()
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                if (path == "/api/file") return MockResponse()
                    .setHeader("Content-Type", "application/octet-stream").setHeader("X-File-Kind", "image")
                    .setBody(okio.Buffer().write(previewBytes))
                if (path == "/api/super/dismiss") {
                    dismissRequests.add(request.body.readUtf8())
                    return MockResponse().setResponseCode(if (dismissFailure.get()) 500 else 200)
                        .setBody(if (dismissFailure.get()) "{\"error\":\"test failure\"}" else "{\"ok\":true}")
                }
                if (path == "/api/super/say") chatRequests.add(request.body.readUtf8())
                // Keep the fixture stable while testing the production dismissal path.
                if (pendingMode.get() && path == "/api/mobile/sync") return MockResponse().setResponseCode(503)
                val body = when {
                    path == "/api/external" -> Json.encodeToString(ExternalSessionsResponse(listOf(
                        ExternalSession(id = "archive", kind = "codex", app = "Codex", title = "归档会话", cwd = "/tmp/collie-plus", updated = "2026-11-29T23:00:00Z")
                    )))
                    path == "/api/history" -> "{\"sessions\":[]}"
                    path.endsWith("/snapshot") && path.contains("/external/") -> Json.encodeToString(ExternalTranscriptSnapshot(
                        msgs = (1..24).map { PaneMessage(kind = "assistant", text = "归档 $it") }, earlier = 12))
                    path.endsWith("/earlier") -> Json.encodeToString(SessionTranscript(
                        messages = (1..12).map { PaneMessage(kind = "assistant", text = "更早归档 $it") }))
                    path.startsWith("/api/mobile/panes/") -> Json.encodeToString(MobilePaneSnapshot(ok = true, kind = "codex-${terminalCount.get()}", structured = true,
                        messages = (1..terminalCount.get()).map { PaneMessage(kind = "assistant", text = "终端消息 $it") },
                        screenText = (1..terminalCount.get() * 3).joinToString("\n") { "日志 $it" }))
                    else -> "{}"
                }
                return MockResponse().setHeader("Content-Type", "application/json").setBody(body)
            }
        }
        server.start()
        compose.runOnIdle {
            repository = (compose.activity.application as CollieApp).repository
            @Suppress("UNCHECKED_CAST")
            state = CollieRepository::class.java.getDeclaredField("_state").apply { isAccessible = true }
                .get(repository) as MutableStateFlow<AppUiState>
            val cfg = ServerConfig(primaryUrl = server.url("/").toString(), token = "test", hubName = "测试 Hub")
            repository.prefs.save(cfg)
            state.value = AppUiState(
                config = cfg,
                connectionState = ConnectionState.OFFLINE,
                entries = (1..30).map { ChatEntry(id = "e$it", role = "collie", text = "回复 $it") },
                router = RouterView(alive = true, paneId = "test-pane", kind = "codex")
            )
        }
        compose.waitForIdle()
    }

    @After fun closeServer() { server.close() }

    private fun awaitText(text: String) {
        compose.waitUntil(5000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun openTerminal() {
        compose.onNodeWithContentDescription("Worker 舰队与终端").performClick()
        compose.onNodeWithText("查看终端").performClick()
        awaitText("终端消息 30")
    }

    private fun capture(name: String) {
        compose.runOnIdle {
            val root = if (name.startsWith("v112-preview-")) org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView else compose.activity.window.decorView
            val image = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            root.draw(android.graphics.Canvas(image))
            val folder = if (name.startsWith("v112-")) "v112" else if (name.startsWith("pending-")) "v111" else "v110"
            val file = File("build/outputs/$folder/$name.png").apply { parentFile?.mkdirs() }
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test fun paneOverlayPreservesDraftQuoteAndExpandedToolsWithoutRestoringFocus() {
        compose.onNodeWithText("回复 30").performTouchInput { longClick() }
        compose.onNodeWithText("引用并回复此条消息").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("未发送草稿")
        compose.onNodeWithContentDescription("扩展：相册、文件与派活目标").performClick()
        compose.onNode(hasSetTextAction()).assertIsNotFocused()
        capture("chat-light")
        openTerminal()
        compose.onNodeWithText("跟随最新输出 ↓").assertDoesNotExist()
        capture("terminal-light")
        compose.onNodeWithContentDescription("返回主对话").performClick()
        compose.onNodeWithText("未发送草稿").assertExists()
        compose.onNodeWithText("Collie：回复 30").assertExists()
        compose.onNodeWithText("相册").assertExists()
        compose.onNode(hasSetTextAction()).assertIsNotFocused()
    }

    @Test fun backClosesToolsThenEmptyQuoteBeforeLeavingMainChat() {
        compose.onNodeWithText("回复 30").performTouchInput { longClick() }
        compose.onNodeWithText("引用并回复此条消息").performClick()
        compose.onNodeWithContentDescription("扩展：相册、文件与派活目标").performClick()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("相册").assertDoesNotExist()
        compose.onNodeWithText("Collie：回复 30").assertExists()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("Collie：回复 30").assertDoesNotExist()
        compose.onNodeWithContentDescription("话题抽屉").assertExists()
    }

    @Test fun browsingHistoryShowsReturnPillAndReturnsToActualLastMessageWithEarlierHeader() {
        compose.runOnIdle { state.value = state.value.copy(hasEarlier = true) }
        compose.onNodeWithText("回复 30").performTouchInput { swipeDown() }
        compose.onNodeWithText("回到底部 ↓").performClick()
        compose.onNodeWithText("回复 30").assertIsDisplayed()
    }
    @Test @Config(qualifiers = "w400dp-h850dp-night")
    fun darkChatAndDrawerRenderWithSharedBrandAndSections() {
        capture("chat-dark")
        compose.onNodeWithContentDescription("话题抽屉").performClick()
        awaitText("归档会话")
        compose.onNodeWithText("话题 · 1").assertExists()
        compose.onNodeWithText("最近会话 · 1").assertExists()
        capture("drawer-dark")
    }

    @Test fun recentPrependKeepsReadingAnchorAndArchiveOverlayPreservesDraft() {
        compose.onNode(hasSetTextAction()).performTextInput("归档返回草稿")
        compose.onNodeWithContentDescription("话题抽屉").performClick()
        awaitText("归档会话")
        compose.onNodeWithText("归档会话").performClick()
        awaitText("归档 24")
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        val anchorTop = compose.onNodeWithText("归档 1").fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithText("加载更早消息").performClick()
        compose.waitUntil(5000) { repository.recentSessions.detail.value.messages.size == 36 }
        compose.waitForIdle()
        compose.onNodeWithText("归档 1").assertIsDisplayed()
        org.junit.Assert.assertEquals(anchorTop, compose.onNodeWithText("归档 1").fetchSemanticsNode().boundsInRoot.top, 1f)
        compose.onNodeWithText("归档 24").assertDoesNotExist()
        capture("archive-light")
        compose.onNodeWithContentDescription("返回会话列表").performClick()
        compose.onNodeWithText("归档返回草稿").assertExists()
        compose.onNode(hasSetTextAction()).assertIsNotFocused()
    }

    @Test fun terminalPollingDoesNotPullReaderDownAfterUserScrollsUp() {
        openTerminal()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(4)
        compose.onNodeWithText("跟随最新输出 ↓").assertExists()
        terminalCount.set(35)
        // Advance across at least one 950 ms poll while retaining the reader's anchor.
        compose.mainClock.advanceTimeBy(1100)
        awaitText("codex-35 · test-pane")
        compose.onNodeWithText("终端消息 5").assertIsDisplayed()
        compose.onNodeWithText("终端消息 35").assertDoesNotExist()
        compose.onNodeWithText("跟随最新输出 ↓").performClick()
        awaitText("终端消息 35")
        compose.onNodeWithText("终端消息 35").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回主对话").performClick()
    }

    @Test fun rawTerminalPollingPreservesScrollUntilFollowIsTapped() {
        openTerminal()
        compose.onNodeWithText("终端").performClick()
        val output = compose.onNodeWithTag("terminal-output")
        output.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f, -220f) }
        compose.waitForIdle()
        val oldPosition = output.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange].value()
        val originalRange = output.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange]
        org.junit.Assert.assertTrue("Fixture must be scrollable and away from bottom", originalRange.maxValue() - oldPosition > 100f)
        terminalCount.set(35)
        compose.mainClock.advanceTimeBy(1100)
        awaitText("codex-35 · test-pane")
        org.junit.Assert.assertEquals(oldPosition, output.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange].value(), 1f)
        compose.onNodeWithText("跟随最新输出 ↓").performClick()
        compose.waitForIdle()
        val range = output.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange]
        org.junit.Assert.assertTrue(range.maxValue() - range.value() <= 48f)
        capture("terminal-raw-light")
        compose.onNodeWithContentDescription("返回主对话").performClick()
    }

    @Test fun programmaticScrollKeepsFocusAndUserScrollDismissesIt() {
        compose.onNode(hasSetTextAction()).performTextInput("浏览历史草稿")
        compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText("回复 30"))).performScrollToIndex(15)
        compose.onNode(hasSetTextAction()).assertIsFocused()
        compose.onNodeWithText("回复 16").performTouchInput { swipeUp() }
        compose.onNode(hasSetTextAction()).assertIsNotFocused()
        compose.onNodeWithText("浏览历史草稿").assertExists()
    }

    @Test fun backClosesStickyBeforeDispatchAndEmptyQuote() {
        compose.runOnIdle { state.value = state.value.copy(pending = listOf(PendingItem(id = "e30", summary = "等待拍板"))) }
        compose.onNodeWithContentDescription("扩展：相册、文件与派活目标").performClick()
        compose.onNodeWithText("展开 ▼").performClick()
        compose.onNodeWithText("⚡ 待拍板：等待拍板").assertExists()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("⚡ 待拍板：等待拍板").assertDoesNotExist()
        compose.onNodeWithText("相册").assertExists()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("相册").assertDoesNotExist()
    }

    private fun seedPending(single: Boolean = false) {
        pendingMode.set(true)
        compose.runOnIdle {
            val opt = ChatEntry(id = "e30", role = "collie", text = "选择发布渠道", options = listOf("正式", "测试"))
            val check = ChatEntry(id = "e29", role = "collie", text = "线下审批", check = true)
            state.value = state.value.copy(
                entries = if (single) listOf(opt) else listOf(check, opt),
                pending = if (single) listOf(PendingItem(id = "e30", summary = "选择发布渠道")) else listOf(
                    PendingItem(id = "e29", summary = "线下审批", check = true),
                    PendingItem(id = "e30", summary = "选择发布渠道")),
                pinned = listOf(PinnedItem(id = "e30", summary = "选择发布渠道"))
            )
        }
    }

    @Test fun collapsedPendingDeleteIsIndependentAndKeepsPinnedMessage() {
        seedPending(single = true)
        compose.onNode(hasSetTextAction()).performTextInput("保留草稿")
        val button = compose.onNodeWithContentDescription("删除待确认：选择发布渠道")
        val bounds = button.fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue(bounds.width >= 48 && bounds.height >= 48)
        capture("pending-single-light")
        button.performClick()
        compose.waitUntil(5000) { dismissRequests.isNotEmpty() && repository.state.value.entries.first().pick != null }
        compose.onNode(hasSetTextAction()).assertIsNotFocused()
        compose.runOnIdle {
            org.junit.Assert.assertTrue(state.value.pending.isEmpty())
            org.junit.Assert.assertEquals("e30", state.value.pinned.single().id)
            org.junit.Assert.assertNull(state.value.scrollToEntryId)
            org.junit.Assert.assertTrue(dismissRequests.single().contains("e30"))
        }
        compose.onNodeWithText("保留草稿").assertExists()
        compose.onAllNodesWithText("选择发布渠道", substring = true).assertCountEquals(2)
    }

    @Test @Config(qualifiers = "w400dp-h850dp-night")
    fun expandedPendingDeletesEachRowWithoutJumpOrUnpin() {
        seedPending()
        compose.onNodeWithText("展开 ▼").performClick()
        capture("pending-multiple-dark")
        compose.onNodeWithContentDescription("删除待确认：线下审批").performClick()
        compose.waitUntil(5000) { dismissRequests.size == 1 }
        compose.runOnIdle {
            org.junit.Assert.assertEquals(listOf("e30"), state.value.pending.map { it.id })
            org.junit.Assert.assertEquals(1, state.value.pinned.size)
            org.junit.Assert.assertNull(state.value.scrollToEntryId)
        }
        compose.onNodeWithContentDescription("删除待确认：选择发布渠道").performClick()
        compose.waitUntil(5000) { dismissRequests.size == 2 }
        compose.runOnIdle { org.junit.Assert.assertTrue(state.value.pending.isEmpty()) }
    }

    @Test fun bubbleOptAndCheckActionsResolveAndKeepPins() {
        seedPending()
        compose.onNodeWithText("标为已阅").performClick()
        compose.waitUntil(5000) { state.value.entries.first { it.id == "e29" }.pick?.state == "dismissed" }
        compose.onNodeWithText("忽略").performClick()
        compose.waitUntil(5000) { state.value.entries.first { it.id == "e30" }.pick?.state == "dismissed" }
        compose.runOnIdle {
            org.junit.Assert.assertTrue(state.value.pending.isEmpty())
            org.junit.Assert.assertEquals("e30", state.value.pinned.single().id)
        }
        compose.onNodeWithText("标为已阅").assertDoesNotExist()
        compose.onNodeWithText("忽略").assertDoesNotExist()
        compose.onNodeWithText("已阅").assertExists()
        compose.onNodeWithText("已忽略").assertExists()
    }

    @Test fun customReplyQuotesDecisionFocusesComposerAndSendsReference() {
        seedPending(single = true)
        compose.onNodeWithText("自定义回复").performClick()
        compose.onNodeWithText("Collie：选择发布渠道").assertExists()
        compose.onNode(hasSetTextAction()).assertIsFocused()
        compose.onNode(hasSetTextAction()).performTextInput("我想换个渠道")
        capture("v112-custom-reply-light")
        compose.onNodeWithContentDescription("发送").performClick()
        compose.waitUntil(5000) { chatRequests.isNotEmpty() }
        val sent = Json.parseToJsonElement(chatRequests.last()).toString()
        org.junit.Assert.assertTrue(sent.contains("我想换个渠道"))
        org.junit.Assert.assertTrue(sent.contains("e30"))
        org.junit.Assert.assertEquals("e30", Json.parseToJsonElement(chatRequests.last()).let { (it as kotlinx.serialization.json.JsonObject)["re"] }.let { (it as kotlinx.serialization.json.JsonPrimitive).content })
        org.junit.Assert.assertFalse(sent.contains("\"pick\":true"))
        compose.onNodeWithText("Collie：选择发布渠道").assertDoesNotExist()
    }

    @Test fun imagePreviewOpenCloseAndBackPreserveComposer() {
        pendingMode.set(true)
        for (inline in listOf(false, true)) {
            val path = if (inline) "/tmp/inline.png" else "/tmp/photo.png"
            compose.runOnIdle {
                state.value = state.value.copy(entries = listOf(ChatEntry(
                    id = "preview", role = "collie", text = if (inline) "[image:$path]" else "动图附件",
                    files = if (inline) emptyList() else listOf(path)
                )))
            }
            compose.onNodeWithContentDescription(path).performClick()
            compose.onNodeWithContentDescription("全屏预览：$path").assertIsDisplayed()
            compose.waitUntil(5000) { compose.onAllNodes(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo.Indeterminate)).fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithText("图片加载失败，请关闭后重试").assertDoesNotExist()
            capture("v112-preview-${if (inline) "inline" else "attachment"}")
            compose.onNodeWithContentDescription("关闭图片预览").performClick()
            compose.onNodeWithContentDescription("全屏预览：$path").assertDoesNotExist()
            compose.onNodeWithContentDescription(path).performClick()
            compose.runOnIdle { org.robolectric.shadows.ShadowDialog.getLatestDialog().onBackPressed() }
            compose.onNodeWithContentDescription("全屏预览：$path").assertDoesNotExist()
        }
    }

    @Test fun imageDoubleTapActuallyEnlargesRenderedPixels() {
        pendingMode.set(true)
        val path = "/tmp/zoom-regression.png"
        compose.runOnIdle {
            state.value = state.value.copy(entries = listOf(ChatEntry(
                id = "zoom", role = "collie", text = "缩放测试", files = listOf(path))))
        }
        compose.onNodeWithContentDescription(path).performClick()
        val preview = compose.onNodeWithContentDescription("全屏预览：$path")
        compose.waitUntil(5000) { compose.onAllNodes(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo.Indeterminate)).fetchSemanticsNodes().isEmpty() }
        fun redPixels(): Int {
            var count = 0
            compose.runOnIdle {
                val view = org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(android.graphics.Canvas(bitmap))
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                count = pixels.count { android.graphics.Color.red(it) > 240 && android.graphics.Color.green(it) < 20 }
                bitmap.recycle()
            }
            return count
        }
        capture("v112-preview-zoom-before")
        val before = redPixels()
        org.junit.Assert.assertTrue("Fixture must render red image", before > 10000)
        preview.performTouchInput { doubleClick() }
        compose.waitForIdle()
        capture("v112-preview-zoom-after")
        val after = redPixels()
        org.junit.Assert.assertTrue("Double tap must visibly enlarge image: before=$before after=$after", after > before * 1.5f)
    }

    @Test fun failedPendingDeleteRestoresItemAndShowsRetryMessage() {
        seedPending(single = true)
        dismissFailure.set(true)
        compose.onNodeWithContentDescription("删除待确认：选择发布渠道").performClick()
        compose.waitUntil(5000) { state.value.statusBanner == "删除待确认失败，请重试" }
        compose.onNodeWithContentDescription("删除待确认：选择发布渠道").assertExists()
        compose.runOnIdle { org.junit.Assert.assertNull(state.value.entries.single().pick) }
    }

}
