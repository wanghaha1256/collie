package com.collie.client

import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.collie.client.data.*
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** Actual production activity, authenticated HTTP image requests, real Android input/compositor. */
@RunWith(AndroidJUnit4::class)
class ImageZoomDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private lateinit var server: MockWebServer
    private lateinit var state: MutableStateFlow<AppUiState>
    private val imageRequests = CopyOnWriteArrayList<RecordedRequest>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Before fun setup() {
        server = MockWebServer()
        fun fixture(width: Int, height: Int): ByteArray {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            canvas.drawColor(Color.RED)
            canvas.drawRect(width / 2f, 0f, width.toFloat(), height.toFloat(), android.graphics.Paint().apply { color = Color.BLUE })
            if (height > width * 2) canvas.drawRect(0f, height * 0.45f, width.toFloat(), height * 0.55f, android.graphics.Paint().apply { color = Color.WHITE })
            return java.io.ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it); bitmap.recycle() }.toByteArray()
        }
        val wide = fixture(1600, 900)
        val tall = fixture(240, 2400)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.requestUrl!!.encodedPath == "/api/file") {
                    imageRequests.add(request)
                    if (request.getHeader("Authorization") != "Bearer zoom-fixture-token") return MockResponse().setResponseCode(401)
                    return MockResponse().setHeader("Content-Type", "application/octet-stream")
                        .setHeader("X-File-Kind", "image")
                        .setBody(Buffer().write(if (request.requestUrl!!.queryParameter("path")!!.contains("tall")) tall else wide))
                }
                return MockResponse().setResponseCode(503).setBody("{}")
            }
        }
        server.start()
        val fixtureUrl = server.url("/").toString()
        compose.runOnIdle {
            val repo = (compose.activity.application as CollieApp).repository
            @Suppress("UNCHECKED_CAST")
            state = CollieRepository::class.java.getDeclaredField("_state").apply { isAccessible = true }.get(repo) as MutableStateFlow<AppUiState>
            val cfg = ServerConfig(primaryUrl = fixtureUrl, token = "zoom-fixture-token", hubName = "手势回归")
            repo.prefs.save(cfg)
            state.value = AppUiState(config = cfg, connectionState = ConnectionState.OFFLINE,
                entries = listOf(ChatEntry(id = "zoom", role = "collie", text = "图片手势测试", files = listOf("/fixture/wide.png", "/fixture/tall.png"))))
        }
    }
    @After fun teardown() { server.close() }

    private fun surface() = compose.onNodeWithTag("image-zoom-viewport")
    private fun scale(): Int = surface().fetchSemanticsNode().config[SemanticsProperties.StateDescription].removePrefix("缩放 ").removeSuffix("%").toInt()
    private fun open(path: String) {
        compose.onNodeWithContentDescription(path).performScrollTo().performClick()
        compose.waitUntil(10000) {
            compose.onAllNodesWithTag("image-zoom-viewport").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodes(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo.Indeterminate)).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithText("图片加载失败，请关闭后重试").assertDoesNotExist()
        assertEquals(100, scale())
    }
    private fun screenshot(name: String): Bitmap {
        compose.waitForIdle()
        // Wait for Android's compositor, beyond Compose idling/layout completion.
        instrumentation.waitForIdleSync()
        Thread.sleep(160)
        val bitmap = instrumentation.uiAutomation.takeScreenshot()!!
        val dir = File(compose.activity.getExternalFilesDir(null), "image-zoom").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return bitmap
    }
    private fun redCount(bitmap: Bitmap): Int {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels.count { Color.red(it) > 240 && Color.green(it) < 20 && Color.blue(it) < 20 }
    }
    private fun boundary(bitmap: Bitmap): Int {
        val y = bitmap.height / 2
        return (1 until bitmap.width).first { x -> Color.blue(bitmap.getPixel(x, y)) > 200 && Color.red(bitmap.getPixel(x, y)) < 30 }
    }
    private fun pinch(factor: Float, focusX: Float = 0.6f) {
        surface().performTouchInput {
            val focus = Offset(width * focusX, height * 0.5f)
            val distance = width * 0.12f
            down(0, focus - Offset(distance, 0f)); down(1, focus + Offset(distance, 0f))
            for (i in 1..15) {
                val d = distance * (1f + (factor - 1f) * i / 15f)
                moveTo(0, focus - Offset(d, 0f), delayMillis = 16)
                moveTo(1, focus + Offset(d, 0f), delayMillis = 0)
            }
            up(0); up(1)
        }
        compose.waitForIdle()
    }

    @Test fun attachmentPinchCentroidDoubleTapDragBoundsCloseBackAndReset() {
        open("/fixture/wide.png")
        val fit = screenshot("01-fit")
        val b0 = boundary(fit)
        val rect = surface().fetchSemanticsNode().boundsInRoot
        val focus = rect.left + rect.width * 0.6f
        pinch(2f)
        val zoom = screenshot("02-pinch")
        assertTrue("Actual pinch must zoom: ${scale()}", scale() in 160..210)
        assertTrue("Actual rendered pixels must grow", redCount(zoom) > redCount(fit) * 1.4f)
        val expectedBoundary = focus + (b0 - focus) * scale() / 100f
        assertEquals("Zoom must stay about off-center fingers", expectedBoundary, boundary(zoom).toFloat(), 25f)
        surface().performTouchInput { swipe(center, center + Offset(width * 0.15f, 0f), 320) }
        val dragged = screenshot("03-drag")
        assertTrue("Single finger must move actual image", boundary(dragged) > boundary(zoom) + 30)
        repeat(3) { surface().performTouchInput { swipe(centerLeft + Offset(10f, 0f), centerRight - Offset(10f, 0f), 250) } }
        val edge = screenshot("04-clamped")
        val row = edge.height / 2
        assertTrue("No blank inside viewport at clamp", Color.red(edge.getPixel(rect.left.toInt() + 8, row)) > 200)
        surface().performTouchInput { doubleClick() }
        assertEquals(100, scale())
        surface().performTouchInput { doubleClick(center + Offset(width * 0.1f, 0f)) }
        assertEquals(250, scale())
        screenshot("05-double-tap")
        compose.onNodeWithContentDescription("关闭图片预览").performClick()
        surface().assertDoesNotExist()
        open("/fixture/tall.png")
        screenshot("06-tall-fit")
        pinch(3f, 0.5f)
        assertTrue(scale() > 250)
        val tallZoom = screenshot("07a-tall-zoom")
        surface().performTouchInput { swipe(center, center + Offset(0f, height * 0.2f), 300) }
        val tallDrag = screenshot("07-tall-drag")
        var changed = 0
        for (y in 0 until tallZoom.height step 4) for (x in 0 until tallZoom.width step 4) {
            if (tallZoom.getPixel(x, y) != tallDrag.getPixel(x, y)) changed++
        }
        assertTrue("Long image must visibly pan vertically", changed > 500)
        instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        compose.waitUntil(3000) { compose.onAllNodesWithTag("image-zoom-viewport").fetchSemanticsNodes().isEmpty() }
        open("/fixture/wide.png")
        assertEquals(100, scale())
        assertTrue(imageRequests.all { it.requestUrl!!.queryParameter("as") == "image" && it.getHeader("Authorization") == "Bearer zoom-fixture-token" })
    }

    @Test fun inlinePreviewOrientationAndPinchLimits() {
        compose.runOnIdle { state.value = state.value.copy(entries = listOf(ChatEntry(id = "inline", role = "collie", text = "[image:/fixture/wide-inline.png]"))) }
        open("/fixture/wide-inline.png")
        surface().performTouchInput { doubleClick() }
        assertEquals(250, scale())
        compose.runOnIdle { compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        compose.waitUntil(5000) { surface().fetchSemanticsNode().boundsInRoot.width > surface().fetchSemanticsNode().boundsInRoot.height }
        assertEquals(100, scale())
        screenshot("08-landscape-fit")
        pinch(2f)
        assertTrue(scale() > 180)
        val landscape = screenshot("09-landscape-pinch")
        assertEquals("Fullscreen black canvas must cover physical left edge", Color.BLACK, landscape.getPixel(8, landscape.height / 2))
        var closePixels = 0
        for (y in 70 until 260) for (x in landscape.width - 180 until landscape.width) {
            val pixel = landscape.getPixel(x, y)
            if (Color.red(pixel) > 240 && Color.green(pixel) > 240 && Color.blue(pixel) > 240) closePixels++
        }
        assertTrue("Landscape close icon must be visible on the physical screen", closePixels > 100)
        compose.onNodeWithContentDescription("关闭图片预览").performTouchInput { click() }
        surface().assertDoesNotExist()
        open("/fixture/wide-inline.png")
        repeat(4) { pinch(2f, 0.5f) }
        assertEquals(800, scale())
        repeat(6) { pinch(0.5f, 0.5f) }
        assertEquals(100, scale())
        compose.runOnIdle { compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        compose.waitUntil(5000) { surface().fetchSemanticsNode().boundsInRoot.height > surface().fetchSemanticsNode().boundsInRoot.width }
        assertEquals(100, scale())
        screenshot("10-portrait-reset")
        compose.onNodeWithContentDescription("关闭图片预览").performClick()
        surface().assertDoesNotExist()
    }
}
