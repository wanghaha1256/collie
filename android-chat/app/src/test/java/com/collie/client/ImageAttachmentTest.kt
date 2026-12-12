package com.collie.client

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import org.robolectric.RuntimeEnvironment
import com.collie.client.ui.components.buildChatImageLoader
import coil.ImageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.collie.client.data.CollieApiClient
import com.collie.client.data.ServerConfig
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageAttachmentTest {
    @Test fun imageUrlsEncodePathsAndRequestImageBytesWithoutLeakingToken() {
        val api = CollieApiClient(Json)
        val cfg = ServerConfig(primaryUrl = "https://relay.example/base/", token = "secret")
        for (ext in listOf("png", "JPG", "jpeg", "webp", "gif", "GIF")) {
            val path = "/tmp/中文 & #+?截图.$ext"
            val url = api.filePreviewUrl(cfg, path).toHttpUrl()
            assertEquals(path, url.queryParameter("path"))
            assertEquals("image", url.queryParameter("as"))
            assertEquals("/base/api/file", url.encodedPath)
            assertFalse(url.toString().contains("secret"))
        }
        val file = api.filePreviewUrl(cfg, "/tmp/readme.pdf").toHttpUrl()
        assertNull(file.queryParameter("as"))
    }

    @Test fun imagePreviewFollowsResolvedLanEndpoint() = runBlocking {
        MockWebServer().use { lan ->
            lan.enqueue(MockResponse().setBody("{}"))
            val cfg = ServerConfig(primaryUrl = "https://relay.example", lanUrl = lan.url("/").toString(), token = "token")
            val api = CollieApiClient(Json)
            api.resolveActiveBaseUrl(cfg, forceCheck = true)
            val url = api.filePreviewUrl(cfg, "/tmp/photo.png").toHttpUrl()
            assertEquals(lan.port, url.port)
            assertEquals("image", url.queryParameter("as"))
            assertEquals("/api/version", lan.takeRequest().path)
        }
    }

    @Test @Config(sdk = [28])
    fun octetStreamGif89aAnd87aDecodeToAnimatedDrawable() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val fixture = javaClass.getResourceAsStream("/two-frame.gif")!!.use { it.readBytes() }
        MockWebServer().use { server ->
            val api = CollieApiClient(Json)
            val cfg = ServerConfig(primaryUrl = server.url("/").toString(), token = "gif-token")
            val loader = buildChatImageLoader(context, api.buildImageClient(cfg))
            try {
                for (signature in listOf("GIF89a", "GIF87a")) {
                    val bytes = fixture.copyOf().also { signature.toByteArray().copyInto(it) }
                    server.enqueue(MockResponse().setHeader("Content-Type", "application/octet-stream")
                        .setHeader("X-File-Kind", "image").setBody(Buffer().write(bytes)))
                    val future = java.util.concurrent.CompletableFuture.supplyAsync {
                        runBlocking { loader.execute(ImageRequest.Builder(context)
                            .data(api.filePreviewUrl(cfg, "/tmp/$signature.gif"))
                            .size(1, 1).allowHardware(false).build()) }
                    }
                    val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10)
                    while (!future.isDone && System.nanoTime() < deadline) {
                        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                        Thread.sleep(5)
                    }
                    val result = future.get(1, java.util.concurrent.TimeUnit.SECONDS)
                    if (result is coil.request.ErrorResult) throw AssertionError("$signature decode failed", result.throwable)
                    assertTrue("$signature: $result", result is SuccessResult)
                    val drawable = (result as SuccessResult).drawable
                    assertTrue("Must remain animated: ${drawable.javaClass}", drawable is android.graphics.drawable.Animatable)
                    assertEquals(1, drawable.intrinsicWidth)
                    assertEquals(1, drawable.intrinsicHeight)
                    // ImageDecoderDecoder wraps the native animated drawable to preserve scaling.
                    if (android.os.Build.VERSION.SDK_INT >= 28) {
                        assertTrue(drawable is coil.drawable.ScaleDrawable)
                        assertTrue((drawable as coil.drawable.ScaleDrawable).child is android.graphics.drawable.AnimatedImageDrawable)
                    } else {
                        assertTrue(drawable is coil.drawable.MovieDrawable)
                    }
                    val request = server.takeRequest()
                    assertEquals("image", request.requestUrl!!.queryParameter("as"))
                    assertEquals("Bearer gif-token", request.getHeader("Authorization"))
                }
            } finally { loader.shutdown() }
        }
    }

    // Robolectric's native runtime does not implement pre-28 Movie.decodeStream.
    // Verify the fallback registration and real HTTP byte sniff separately; native decode is above.
    @Test @Config(sdk = [28])
    fun fallbackGifFactoryRecognizesOctetStreamHttpBytes() {
        val context = RuntimeEnvironment.getApplication()
        MockWebServer().use { server ->
            val api = CollieApiClient(Json)
            val cfg = ServerConfig(primaryUrl = server.url("/").toString(), token = "legacy-token")
            val client = api.buildImageClient(cfg)
            val loader = buildChatImageLoader(context, client)
            try {
                val factory = coil.decode.GifDecoder.Factory()
                assertTrue(loader.components.decoderFactories.any { it is coil.decode.ImageDecoderDecoder.Factory })
                for (signature in listOf("GIF89a", "GIF87a")) {
                    val bytes = javaClass.getResourceAsStream("/two-frame.gif")!!.use { it.readBytes() }
                    signature.toByteArray().copyInto(bytes)
                    server.enqueue(MockResponse().setHeader("Content-Type", "application/octet-stream")
                        .setHeader("X-File-Kind", "image").setBody(Buffer().write(bytes)))
                    client.newCall(okhttp3.Request.Builder().url(api.filePreviewUrl(cfg, "/tmp/$signature.gif")).build())
                        .execute().use { response ->
                            val source = coil.decode.ImageSource(Buffer().write(response.body!!.bytes()), context)
                            val result = coil.fetch.SourceResult(source, "application/octet-stream", coil.decode.DataSource.NETWORK)
                            assertTrue(factory.create(result, coil.request.Options(context), loader) is coil.decode.GifDecoder)
                            source.close()
                        }
                    assertEquals("Bearer legacy-token", server.takeRequest().getHeader("Authorization"))
                }
            } finally { loader.shutdown() }
        }
    }

    @Test fun coilDecodesAuthenticatedOctetStreamPngJpegAndWebp() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        MockWebServer().use { server ->
            val api = CollieApiClient(Json)
            val cfg = ServerConfig(primaryUrl = server.url("/").toString(), token = "test-token")
            val loader = ImageLoader.Builder(context).okHttpClient(api.buildImageClient(cfg)).build()
            try {
                for ((ext, format) in listOf("png" to Bitmap.CompressFormat.PNG,
                    "jpeg" to Bitmap.CompressFormat.JPEG, "webp" to Bitmap.CompressFormat.WEBP)) {
                    val original = Bitmap.createBitmap(7, 5, Bitmap.Config.ARGB_8888)
                    original.eraseColor(android.graphics.Color.RED)
                    val bytes = ByteArrayOutputStream().also { assertTrue(original.compress(format, 100, it)) }.toByteArray()
                    server.enqueue(MockResponse().setHeader("Content-Type", "application/octet-stream")
                        .setHeader("X-File-Kind", "image").setBody(Buffer().write(bytes)))
                    val requestToDecode = ImageRequest.Builder(context)
                        .data(api.filePreviewUrl(cfg, "/tmp/sample.$ext")).size(7, 5).allowHardware(false).build()
                    // Pump the real Android main looper: Coil may have been initialized by Compose
                    // before this test, so replacing Dispatchers.Main would leave a cached dispatcher.
                    val future = java.util.concurrent.CompletableFuture.supplyAsync {
                        runBlocking { loader.execute(requestToDecode) }
                    }
                    val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10)
                    while (!future.isDone && System.nanoTime() < deadline) {
                        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                        Thread.sleep(5)
                    }
                    val result = future.get(1, java.util.concurrent.TimeUnit.SECONDS)
                    assertTrue("$ext: $result", result is SuccessResult)
                    val bitmap = ((result as SuccessResult).drawable as BitmapDrawable).bitmap
                    assertEquals(7, bitmap.width)
                    assertEquals(5, bitmap.height)
                    assertTrue(android.graphics.Color.red(bitmap.getPixel(3, 2)) > 200)
                    val request = server.takeRequest()
                    assertEquals("image", request.requestUrl!!.queryParameter("as"))
                    assertEquals("Bearer test-token", request.getHeader("Authorization"))
                }
            } finally { loader.shutdown() }
        }
    }
}
