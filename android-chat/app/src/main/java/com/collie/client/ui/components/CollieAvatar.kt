package com.collie.client.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import com.collie.client.R

@Composable
fun CollieAvatar(modifier: Modifier = Modifier) {
    Box(modifier.clip(CircleShape)) {
        Image(painterResource(R.drawable.ic_launcher_background), null, Modifier.matchParentSize())
        Image(painterResource(R.drawable.ic_launcher_foreground), "Collie 边牧", Modifier.matchParentSize().graphicsLayer { scaleX = 1.5f; scaleY = 1.5f })
    }
}
