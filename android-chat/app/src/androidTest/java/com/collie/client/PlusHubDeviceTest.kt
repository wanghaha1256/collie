package com.collie.client

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.runner.RunWith
import java.net.URL
import java.io.File
import android.graphics.Bitmap

@RunWith(AndroidJUnit4::class)
class PlusHubDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun sendReplyAndResume() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("plusFixture") == "true")
        val base = "http://127.0.0.1:19887"
        val repo = (compose.activity.application as CollieApp).repository
        val code = URL("$base/fixture/pair").readText()
        val inputs = compose.onAllNodes(hasSetTextAction())
        inputs[0].performTextReplacement(base)
        inputs[2].performTextReplacement(code)
        compose.waitForIdle()
        compose.onNodeWithText("立即配对并进入工作台").performScrollTo().assertIsEnabled().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.waitUntil(25000) { repo.prefs.load().isPaired }
        val paired = repo.prefs.load()
        fun capture(name: String) {
            compose.waitForIdle()
            // Let SurfaceFlinger present the asserted Compose frame.
            android.os.SystemClock.sleep(350)
            val screen = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()!!
            File(compose.activity.getExternalFilesDir(null), "$name.png").outputStream().use {
                check(screen.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        }
        fun visible(text: String) {
            try { compose.waitUntil(25000) {
                val matches = compose.onAllNodesWithText(text)
                matches.fetchSemanticsNodes().indices.any { matches[it].isDisplayed() }
            } } catch (e: Throwable) { capture("Timeout"); throw e }
        }
        fun send(text: String) {
            compose.onNode(hasSetTextAction()).performTextInput(text)
            compose.onNodeWithContentDescription("发送").assertIsEnabled().performClick()
            compose.waitUntil(15000) { repo.state.value.entries.any { it.text==text } || repo.state.value.outbox.any { it.errorText.isNotBlank() } }
            Assert.assertTrue("outbox send failed",repo.state.value.outbox.none { it.errorText.isNotBlank() })
            compose.activity.runOnUiThread {
                val view = compose.activity.window.decorView
                compose.activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                    .hideSoftInputFromWindow(view.windowToken, 0)
            }
            compose.waitForIdle()
            val newest = compose.onAllNodesWithText("回到底部", substring = true)
            if (newest.fetchSemanticsNodes().isNotEmpty()) newest.onFirst().performClick()
            capture("Before$text")
            Assert.assertEquals("queued", repo.state.value.entries.single { it.text == text }.receipt?.state)
            visible("已收到 · 等待处理")
            capture("Received$text")
            if (text == "Fail") {
                URL("$base/fixture/fail").readText()
                visible("投递失败 · 测试会话已停止")
                capture("Failed")
                return
            }
            URL("$base/fixture/start").readText()
            visible("处理中 · 正在投递")
            capture("Processing$text")
            URL("$base/fixture/reply").readText()
            compose.waitUntil(15000) { repo.state.value.entries.any { it.text=="Hub $text" } }
            // The IME can shrink the viewport. Use the same return action as a reader.
            compose.waitForIdle()
            val back = compose.onAllNodesWithText("回到底部", substring=true)
            if (back.fetchSemanticsNodes().isNotEmpty()) back.onFirst().performClick()
            visible("Hub $text")
            capture(text)
            compose.waitUntil(10000) { repo.cacheDb.listOutbox().isEmpty() }
        }
        visible("Plus ready")
        capture("Paired")
        send("One")
        visible("回复已完成")
        URL("$base/fixture/cut").readText()
        visible("Offline receipt")
        capture("Reconnect")
        send("Two")
        send("Fail")
        val file = File(compose.activity.cacheDir, "sample.png")
        val bitmap = Bitmap.createBitmap(300, 160, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.rgb(20, 190, 110))
        android.graphics.Canvas(bitmap).drawCircle(150f, 80f, 42f,
            android.graphics.Paint().apply { color = android.graphics.Color.rgb(20, 70, 230) })
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        val path = runBlocking { repo.api.uploadFile(paired, file.name, file, "image/png") }
        compose.waitUntil(15000) { repo.state.value.entries.any { it.files.contains(path) } }
        val down = compose.onAllNodesWithText("回到底部", substring=true)
        if (down.fetchSemanticsNodes().isNotEmpty()) down.onFirst().performClick()
        compose.waitUntil(10000) { compose.onAllNodesWithContentDescription(path).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(path).performScrollTo().performClick()
        compose.waitUntil(15000) {
            val screen = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return@waitUntil false
            val pixel = screen.getPixel(screen.width/2, screen.height/2)
            android.graphics.Color.blue(pixel) > 190 && android.graphics.Color.red(pixel) < 60
        }
        capture("FullImage")
        compose.onNodeWithContentDescription("关闭图片预览").performClick()
        compose.onNodeWithContentDescription("话题抽屉").performClick()
        visible("Sample history")
        compose.onNodeWithText("Sample history").performClick()
        visible("Sample transcript")
        capture("Session")
        compose.onNodeWithContentDescription("返回会话列表").performClick()
        visible("Sample history")
        capture("BackToSessions")
        compose.onNodeWithText("主对话 · Collie").performClick()
        visible("Preview")
        capture("Returned")
        Assert.assertTrue(repo.prefs.load().token == paired.token)
        val cached = repo.cacheDb.queryEntriesForThread("chat:main")
        for (msg in listOf("One","Hub One","Offline receipt","Two","Hub Two")) {
            Assert.assertEquals(msg,1,cached.count { it.text == msg })
        }
        URL("$base/fixture/done").readText()
    }
}
