package com.collie.client.ui.pairing

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import com.collie.client.ui.components.*
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.collie.client.data.CollieRepository
import com.collie.client.data.ServerPrefs
import kotlinx.coroutines.launch

@Composable
fun PairingScreen(repository: CollieRepository) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun dismiss() = dismissKeyboard(focusManager, keyboard)
    val scope = rememberCoroutineScope()
    val saved = remember { repository.prefs.load() }

    var primaryUrl by remember { mutableStateOf(saved.primaryUrl) }
    var lanUrl by remember { mutableStateOf(saved.lanUrl) }
    var codeOrToken by remember { mutableStateOf("") }
    var useDirectToken by remember { mutableStateOf(false) }
    var deviceName by remember { mutableStateOf(saved.deviceName) }
    var allowInsecureTls by remember { mutableStateOf(saved.allowInsecureTls) }
    var busy by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf("") }

    fun applySmartPaste(raw: String) {
        val parsed = ServerPrefs.parsePairingInput(raw)
        if (parsed.baseUrl.isNotBlank()) {
            primaryUrl = parsed.baseUrl
        }
        when {
            parsed.pairCode.isNotBlank() -> {
                useDirectToken = false
                codeOrToken = parsed.pairCode
            }
            parsed.directToken.isNotBlank() -> {
                useDirectToken = true
                codeOrToken = parsed.directToken
            }
        }
        errorMsg = ""
    }

    Surface(
        modifier = Modifier.fillMaxSize().clearFocusOnKeyboardDismiss().dismissKeyboardOnTap { dismiss() },
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CollieAvatar(Modifier.size(48.dp))
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(
                        text = "连接你的 Collie Hub",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "公网跳板机穿透 · 本地电脑双端实时同步",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            OutlinedButton(
                onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                    if (clipText.isBlank()) {
                        errorMsg = "剪贴板为空，请先复制 Hub 启动链接或 collie pair 链接"
                    } else {
                        applySmartPaste(clipText)
                    }
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Outlined.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("一键从剪贴板识别配对链接 / Token")
            }

            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedTextField(
                        value = primaryUrl,
                        onValueChange = {
                            if (it.contains("?pair=") || it.contains("?t=")) {
                                applySmartPaste(it)
                            } else {
                                primaryUrl = it
                            }
                        },
                        label = { Text("主连接地址（公网跳板机 Relay 或 Hub 地址）") },
                        placeholder = { Text("例如 https://relay.example") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                        singleLine = true,
                        leadingIcon = { Icon(Icons.Outlined.Link, contentDescription = null) },
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = lanUrl,
                        onValueChange = { lanUrl = it },
                        label = { Text("局域网直连地址（选填，同 Wi-Fi 自动零延迟直连）") },
                        placeholder = { Text("例如 http://192.168.1.10:7788") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !useDirectToken,
                            onClick = { useDirectToken = false },
                            label = { Text("8 位一次性配对码") }
                        )
                        FilterChip(
                            selected = useDirectToken,
                            onClick = { useDirectToken = true },
                            label = { Text("主访问令牌 (Token)") }
                        )
                    }

                    OutlinedTextField(
                        value = codeOrToken,
                        onValueChange = { codeOrToken = it },
                        label = {
                            Text(if (useDirectToken) "主访问令牌 (?t=...)" else "8 位配对码（运行 collie pair 获取）")
                        },
                        placeholder = {
                            Text(if (useDirectToken) "粘贴 ~/.collie/token 内容" else "例如 ABCD2345")
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Next),
                        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = deviceName,
                        onValueChange = { deviceName = it },
                        label = { Text("本手机显示名称") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { dismiss() }),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("兼容自签名 HTTPS 证书", fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                            Text(
                                "公网 IP 跳板机启用自签证书时保持开启",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(checked = allowInsecureTls, onCheckedChange = { allowInsecureTls = it })
                    }
                }
            }

            if (errorMsg.isNotBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = errorMsg,
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 13.5.sp,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            Button(
                onClick = {
                    dismiss()
                    busy = true
                    errorMsg = ""
                    scope.launch {
                        val res = repository.pairAndConnect(
                            primaryUrl = primaryUrl,
                            lanUrl = lanUrl,
                            pairCodeOrToken = codeOrToken,
                            isDirectToken = useDirectToken,
                            deviceName = deviceName,
                            allowInsecureTls = allowInsecureTls
                        )
                        busy = false
                        res.onFailure { e ->
                            errorMsg = e.message ?: "连接失败，请检查地址与配对码"
                        }
                    }
                },
                enabled = !busy && primaryUrl.isNotBlank() && codeOrToken.isNotBlank(),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.onPrimary,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text("正在配对并同步会话…")
                } else {
                    Text("立即配对并进入工作台", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                )
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("30 秒部署速查", fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                    Text(
                        "1. 公网跳板机运行：collie relay -addr :7789\n" +
                            "2. 本地电脑运行跳板机打印出的 collie serve -relay-url ... 命令\n" +
                            "3. 复制本地终端打印的配对链接，点上方「一键从剪贴板识别」即可接入",
                        fontSize = 12.5.sp,
                        lineHeight = 19.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
