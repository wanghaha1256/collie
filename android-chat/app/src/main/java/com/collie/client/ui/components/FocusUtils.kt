package com.collie.client.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlin.math.abs

fun dismissKeyboard(focusManager: FocusManager, keyboardController: SoftwareKeyboardController?) {
    focusManager.clearFocus(force = true)
    keyboardController?.hide()
}

@OptIn(ExperimentalLayoutApi::class)
fun Modifier.clearFocusOnKeyboardDismiss(): Modifier = composed {
    val focusManager = LocalFocusManager.current
    val visible = WindowInsets.isImeVisible
    var wasVisible by remember { mutableStateOf(visible) }
    LaunchedEffect(visible) {
        if (wasVisible && !visible) focusManager.clearFocus(force = true)
        wasVisible = visible
    }
    this
}

fun Modifier.dismissKeyboardOnTap(onDismiss: () -> Unit): Modifier = composed {
    val latest by rememberUpdatedState(onDismiss)
    pointerInput(Unit) { detectTapGestures(onTap = { latest() }) }
}

/** Programmatic scrolling never dismisses the IME. Only a deliberate finger drag does. */
fun Modifier.dismissKeyboardOnUserScroll(onDismiss: () -> Unit): Modifier = composed {
    val latest by rememberUpdatedState(onDismiss)
    val threshold = with(LocalDensity.current) { 12.dp.toPx() }
    val connection = remember(threshold) {
        object : NestedScrollConnection {
            var distance = 0f
            var dismissed = false
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && !dismissed) {
                    distance += abs(available.y)
                    if (distance > threshold) { latest(); dismissed = true }
                }
                return Offset.Zero
            }
            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                distance = 0f; dismissed = false
                return Velocity.Zero
            }
        }
    }
    nestedScroll(connection)
}

/** One focus target: clickable supplies keyboard focus and ripple through the same source. */
fun Modifier.actionSurface(enabled: Boolean = true, shape: Shape = RoundedCornerShape(12.dp), onClick: () -> Unit): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val pressed by source.collectIsPressedAsState()
    val color = MaterialTheme.colorScheme.primary
    val stroke = with(LocalDensity.current) { 2.dp.toPx() }
    graphicsLayer { scaleX = if (pressed) 0.97f else 1f; scaleY = scaleX }
        .drawWithContent {
            drawContent()
            if (focused) inset(stroke / 2) {
                drawOutline(shape.createOutline(size, layoutDirection, this), color, style = Stroke(stroke))
            }
        }
        .semantics { role = Role.Button }
        .clickable(enabled = enabled, interactionSource = source,
            indication = androidx.compose.material3.ripple(), role = Role.Button, onClick = onClick)
}
