package com.collie.client.ui.components

import android.os.Build
import android.view.WindowManager

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Size as CoilSize
import kotlin.math.roundToInt

/** Translation is in viewport pixels; limits use the fitted image, not its letterbox. */
@Stable
private class ImageTransform(val viewport: IntSize, val image: IntSize) {
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set

    private val fitted: Size
        get() {
            if (image.width <= 0 || image.height <= 0) return Size.Zero
            val fit = minOf(viewport.width.toFloat() / image.width, viewport.height.toFloat() / image.height)
            return Size(image.width * fit, image.height * fit)
        }

    fun transform(centroid: Offset, pan: Offset, zoom: Float) {
        val next = (scale * zoom).coerceIn(1f, 8f)
        val ratio = next / scale
        val center = Offset(viewport.width / 2f, viewport.height / 2f)
        // Keep the image point beneath the gesture centroid stationary while scaling.
        val translated = offset * ratio + (centroid - center) * (1f - ratio) + pan
        val boundsX = ((fitted.width * next - viewport.width) / 2f).coerceAtLeast(0f)
        val boundsY = ((fitted.height * next - viewport.height) / 2f).coerceAtLeast(0f)
        offset = Offset(translated.x.coerceIn(-boundsX, boundsX), translated.y.coerceIn(-boundsY, boundsY))
        scale = next
    }

    fun doubleTap(point: Offset) {
        if (scale > 1.01f) {
            scale = 1f
            offset = Offset.Zero
        } else transform(point, Offset.Zero, 2.5f)
    }
}

@Composable
internal fun FullscreenChatImage(path: String, url: String, imageLoader: ImageLoader, onDismiss: () -> Unit) {
    val context = LocalContext.current
    // Decode the original through the SAME authenticated loader, including animated GIFs.
    val request = remember(context, url) {
        ImageRequest.Builder(context).data(url).size(CoilSize.ORIGINAL).precision(Precision.EXACT).build()
    }
    var loading by remember(path, url) { mutableStateOf(true) }
    var failed by remember(path, url) { mutableStateOf(false) }
    var imageSize by remember(path, url) { mutableStateOf(IntSize.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    // New image, reopening, or orientation/viewport changes start at fit-to-screen.
    val transform = remember(path, url, viewport, imageSize) { ImageTransform(viewport, imageSize) }
    // Recreate the platform window on rotation; retaining it can leave stale window bounds.
    key(LocalConfiguration.current.orientation) {
        Dialog(onDismissRequest = onDismiss,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            val window = (LocalView.current.parent as DialogWindowProvider).window
            DisposableEffect(window) {
                // Let the black canvas cover a landscape cutout too; safeDrawingPadding
                // keeps the image and close target inside its safe area exactly once.
                if (Build.VERSION.SDK_INT >= 28) {
                    window.attributes = window.attributes.apply {
                        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                }
                window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
                onDispose { }
            }
            Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
                Box(Modifier.fillMaxSize().padding(24.dp).clipToBounds()
                    .testTag("image-zoom-viewport")
                    .onSizeChanged { viewport = it }
                    .pointerInput(transform, loading, failed) {
                        detectTapGestures(onDoubleTap = { if (!loading && !failed) transform.doubleTap(it) })
                    }
                    .pointerInput(transform, loading, failed) {
                        detectTransformGestures { centroid, pan, zoom, _ ->
                            if (!loading && !failed) transform.transform(centroid, pan, zoom)
                        }
                    }
                    .semantics { stateDescription = "缩放 ${(transform.scale * 100).roundToInt()}%" }) {
                    AsyncImage(model = request, imageLoader = imageLoader,
                        contentDescription = "全屏预览：$path",
                        onLoading = { loading = true; failed = false },
                        onSuccess = {
                            imageSize = IntSize(it.result.drawable.intrinsicWidth, it.result.drawable.intrinsicHeight)
                            loading = false; failed = false
                        },
                        onError = { loading = false; failed = true },
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().graphicsLayer {
                            scaleX = transform.scale; scaleY = transform.scale
                            translationX = transform.offset.x; translationY = transform.offset.y
                        })
                }
                if (loading) CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
                if (failed) Text("图片加载失败，请关闭后重试", color = Color.White, modifier = Modifier.align(Alignment.Center))
                IconButton(onClick = onDismiss,
                    modifier = Modifier.align(Alignment.TopEnd).padding(12.dp).size(48.dp)
                        .background(Color.Black.copy(alpha = 0.65f), CircleShape)) {
                    Icon(Icons.Outlined.Close, "关闭图片预览", tint = Color.White)
                }
            }
        }
    }
}
