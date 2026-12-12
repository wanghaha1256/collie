package com.collie.client

import androidx.activity.SystemBarStyle
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.invisibleToUser
import com.collie.client.ui.components.dismissKeyboard
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import com.collie.client.data.ConnectionState
import com.collie.client.data.Quote
import com.collie.client.data.RecentSession
import com.collie.client.ui.threads.RecentSessionScreen
import com.collie.client.ui.chat.ChatScreen
import com.collie.client.ui.pairing.PairingScreen
import com.collie.client.ui.terminal.AgentTerminalScreen
import com.collie.client.ui.theme.CollieTheme

private sealed interface OverlayRoute {
    data object None : OverlayRoute
    data class Pane(val paneId: String, val title: String) : OverlayRoute
    data class Recent(val session: RecentSession) : OverlayRoute
}

private data class PendingNotificationPick(
    val entryId: String,
    val option: String
)

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
class MainActivity : ComponentActivity() {

    private var overlay by mutableStateOf<OverlayRoute>(OverlayRoute.None)
    private var pendingNotifPick by mutableStateOf<PendingNotificationPick?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val repo = (application as CollieApp).repository
        handleDeepLinkIntent(intent)

        setContent {
            val dark = isSystemInDarkTheme()
            SideEffect {
                val style = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            CollieTheme {
                val uiState by repo.state.collectAsState()

                if (!uiState.config.isPaired || uiState.connectionState == ConnectionState.UNPAIRED) {
                    PairingScreen(repository = repo)
                } else {
                    val focusManager = LocalFocusManager.current
                    val keyboardController = LocalSoftwareKeyboardController.current
                    fun dismiss() = dismissKeyboard(focusManager, keyboardController)
                    val overlayVisible = overlay != OverlayRoute.None
                    // Keep the last route until its exit animation has completed.
                    var displayedRoute by remember { mutableStateOf<OverlayRoute>(OverlayRoute.None) }
                    LaunchedEffect(overlay) { if (overlayVisible) displayedRoute = overlay }
                    Box(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxSize()
                            .focusProperties { canFocus = !overlayVisible }
                            .then(if (overlayVisible) Modifier.clearAndSetSemantics { invisibleToUser() } else Modifier)
                        ) {
                            ChatScreen(
                                repository = repo,
                                isActive = !overlayVisible && pendingNotifPick == null,
                                onOpenPane = { id, title -> dismiss(); overlay = OverlayRoute.Pane(id, title) },
                                onOpenRecent = { dismiss(); overlay = OverlayRoute.Recent(it) }
                            )
                        }
                        AnimatedVisibility(
                            visible = overlayVisible,
                            enter = slideInHorizontally { it / 4 } + fadeIn(tween(220)),
                            exit = slideOutHorizontally { it / 4 } + fadeOut(tween(180))
                        ) {
                            Surface(Modifier.fillMaxSize()) {
                                when (val route = displayedRoute) {
                                    OverlayRoute.None -> Unit
                                    is OverlayRoute.Recent -> RecentSessionScreen(route.session, repo) {
                                        dismiss(); overlay = OverlayRoute.None
                                    }
                                    is OverlayRoute.Pane -> AgentTerminalScreen(
                                        paneId = route.paneId, title = route.title, repository = repo,
                                        onBack = { dismiss(); overlay = OverlayRoute.None }
                                    )
                                }
                            }
                        }
                    }

                    pendingNotifPick?.let { pickReq ->
                        AlertDialog(
                            onDismissRequest = { pendingNotifPick = null },
                            title = { Text("确认锁屏通知拍板") },
                            text = { Text("是否立即执行你在通知栏点击的选项：「${pickReq.option}」？") },
                            confirmButton = {
                                Button(onClick = {
                                    repo.enqueueMessage(
                                        text = pickReq.option,
                                        reQuote = Quote(entry = pickReq.entryId, who = "Collie", text = pickReq.option),
                                        isPick = true
                                    )
                                    pendingNotifPick = null
                                }) {
                                    Text("确认执行")
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { pendingNotifPick = null }) {
                                    Text("先看看上下文")
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLinkIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        (application as CollieApp).repository.onForegroundChanged(true)
    }

    override fun onPause() {
        (application as CollieApp).repository.onForegroundChanged(false)
        super.onPause()
    }

    private fun handleDeepLinkIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != "collie") return
        val repo = (application as CollieApp).repository
        val thread = data.getQueryParameter("thread").orEmpty().ifBlank { "chat:main" }
        val entry = data.getQueryParameter("entry")?.takeIf { it.isNotBlank() }
        val pick = data.getQueryParameter("pick")?.takeIf { it.isNotBlank() }

        overlay = OverlayRoute.None
        repo.selectThread(thread, targetEntryId = entry)
        if (entry != null && pick != null) {
            pendingNotifPick = PendingNotificationPick(entryId = entry, option = pick)
        }
    }
}
