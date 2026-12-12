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
        runBlocking { repo.pairAndConnect(base, "", code, false, "plus-emulator", false).getOrThrow() }
        val paired = repo.prefs.load()
        fun capture(name: String) {
            compose.waitForIdle()
            val screen = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()!!
            File(compose.activity.getExternalFilesDir(null), "$name.png").outputStream().use {
                check(screen.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        }
        fun visible(text: String) {
            compose.waitUntil(25000) {
                val matches = compose.onAllNodesWithText(text)
                matches.fetchSemanticsNodes().indices.any { matches[it].isDisplayed() }
            }
        }
        fun send(text: String) {
            compose.onNode(hasSetTextAction()).performTextInput(text)
            compose.onNodeWithContentDescription("发送").assertIsEnabled().performClick()
            compose.waitUntil(15000) { repo.state.value.entries.any { it.text==text } || repo.state.value.outbox.any { it.errorText.isNotBlank() } }
            Assert.assertTrue("outbox send failed",repo.state.value.outbox.none { it.errorText.isNotBlank() })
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
        send("One")
        URL("$base/fixture/cut").readText()
        visible("Offline receipt")
        capture("Reconnect")
        send("Two")
        Assert.assertTrue(repo.prefs.load().token == paired.token)
        val cached = repo.cacheDb.queryEntriesForThread("chat:main")
        for (msg in listOf("One","Hub One","Offline receipt","Two","Hub Two")) {
            Assert.assertEquals(msg,1,cached.count { it.text == msg })
        }
        URL("$base/fixture/done").readText()
    }
}
