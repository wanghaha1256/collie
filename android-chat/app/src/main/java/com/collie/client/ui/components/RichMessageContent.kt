package com.collie.client.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.collie.client.data.isPreviewImagePath
import coil.ImageLoader
import coil.compose.AsyncImage

private sealed interface MdBlock {
    data class Paragraph(val text: String) : MdBlock
    data class Heading(val level: Int, val text: String) : MdBlock
    data class CodeFence(val lang: String, val code: String) : MdBlock
    data class BulletItem(val prefix: String, val text: String) : MdBlock
    data class InlineImage(val path: String) : MdBlock
}

private val imgTagRegex = Regex("""\[image:([^\]]+)\]""")
private val inlineTokenRegex = Regex("""(`[^`\n]+`|\*\*[^*\n]+\*\*)""")

private fun parseMarkdownBlocks(raw: String): List<MdBlock> {
    val lines = raw.replace("\r\n", "\n").split('\n')
    val out = mutableListOf<MdBlock>()
    var inFence = false
    var fenceLang = ""
    val fenceBuf = StringBuilder()
    val paraBuf = StringBuilder()

    fun flushPara() {
        if (paraBuf.isNotEmpty()) {
            out.add(MdBlock.Paragraph(paraBuf.toString().trimEnd()))
            paraBuf.clear()
        }
    }

    for (line in lines) {
        val trimmed = line.trim()
        if (trimmed.startsWith("```")) {
            if (!inFence) {
                flushPara()
                inFence = true
                fenceLang = trimmed.removePrefix("```").trim()
                fenceBuf.clear()
            } else {
                out.add(MdBlock.CodeFence(fenceLang, fenceBuf.toString().trimEnd('\n')))
                inFence = false
                fenceLang = ""
                fenceBuf.clear()
            }
            continue
        }
        if (inFence) {
            fenceBuf.append(line).append('\n')
            continue
        }
        if (trimmed.isEmpty()) {
            flushPara()
            continue
        }
        val imgMatch = imgTagRegex.matchEntire(trimmed)
        if (imgMatch != null) {
            flushPara()
            out.add(MdBlock.InlineImage(imgMatch.groupValues[1].trim()))
            continue
        }
        if (trimmed.startsWith("#")) {
            val hashes = trimmed.takeWhile { it == '#' }.length
            if (hashes in 1..4 && trimmed.length > hashes && trimmed[hashes] == ' ') {
                flushPara()
                out.add(MdBlock.Heading(hashes, trimmed.substring(hashes + 1).trim()))
                continue
            }
        }
        val bulletMatch = Regex("""^([-*•]|\d+[.)])\s+(.*)$""").find(trimmed)
        if (bulletMatch != null) {
            flushPara()
            out.add(MdBlock.BulletItem(bulletMatch.groupValues[1], bulletMatch.groupValues[2]))
            continue
        }
        if (paraBuf.isNotEmpty()) paraBuf.append('\n')
        paraBuf.append(line)
    }
    if (inFence && fenceBuf.isNotEmpty()) {
        out.add(MdBlock.CodeFence(fenceLang, fenceBuf.toString().trimEnd('\n')))
    }
    flushPara()
    return out
}

@Composable
private fun rememberStyledInlineText(
    text: String,
    codeBg: Color,
    codeFg: Color
): AnnotatedString {
    return remember(text, codeBg, codeFg) {
        buildAnnotatedString {
            var lastIdx = 0
            for (m in inlineTokenRegex.findAll(text)) {
                if (m.range.first > lastIdx) {
                    append(text.substring(lastIdx, m.range.first))
                }
                val token = m.value
                if (token.startsWith("`") && token.endsWith("`")) {
                    withStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            background = codeBg,
                            color = codeFg,
                            fontSize = 13.5.sp
                        )
                    ) {
                        append(" ${token.substring(1, token.length - 1)} ")
                    }
                } else if (token.startsWith("**") && token.endsWith("**")) {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                        append(token.substring(2, token.length - 2))
                    }
                }
                lastIdx = m.range.last + 1
            }
            if (lastIdx < text.length) {
                append(text.substring(lastIdx))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RichMessageContent(
    text: String,
    files: List<String> = emptyList(),
    textColor: Color = MaterialTheme.colorScheme.onSurface,
    imageLoader: ImageLoader? = null,
    resolveFileUrl: ((String) -> String)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var previewPath by remember(text, files) { mutableStateOf<String?>(null) }
    val blocks = remember(text) { parseMarkdownBlocks(text) }
    val inlineCodeBg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f)
    val inlineCodeFg = MaterialTheme.colorScheme.primary

    previewPath?.let { path ->
        if (imageLoader != null && resolveFileUrl != null) {
            FullscreenChatImage(
                path = path,
                url = resolveFileUrl(path),
                imageLoader = imageLoader,
                onDismiss = { previewPath = null }
            )
        }
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Heading -> {
                    val fontSize = when (block.level) {
                        1 -> 18.sp
                        2 -> 16.5.sp
                        else -> 15.5.sp
                    }
                    Text(
                        text = rememberStyledInlineText(block.text, inlineCodeBg, inlineCodeFg),
                        color = textColor,
                        fontSize = fontSize,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 23.sp
                    )
                }

                is MdBlock.Paragraph -> {
                    Text(
                        text = rememberStyledInlineText(block.text, inlineCodeBg, inlineCodeFg),
                        color = textColor,
                        fontSize = 15.sp,
                        lineHeight = 22.sp
                    )
                }

                is MdBlock.BulletItem -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = if (block.prefix.length == 1) "•" else block.prefix,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.5.sp,
                            modifier = Modifier.padding(end = 6.dp, top = 1.dp)
                        )
                        Text(
                            text = rememberStyledInlineText(block.text, inlineCodeBg, inlineCodeFg),
                            color = textColor,
                            fontSize = 15.sp,
                            lineHeight = 22.sp,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                is MdBlock.CodeFence -> {
                    GestureSafeCodeBlock(
                        language = block.lang,
                        code = block.code,
                        context = context
                    )
                }

                is MdBlock.InlineImage -> {
                    if (imageLoader != null && resolveFileUrl != null) {
                        AsyncImage(
                            model = resolveFileUrl(block.path),
                            imageLoader = imageLoader,
                            contentDescription = block.path,
                            contentScale = ContentScale.FillWidth,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 260.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { previewPath = block.path }
                        )
                    }
                }
            }
        }

        if (files.isNotEmpty()) {
            Spacer(modifier = Modifier.height(2.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                files.forEach { filePath ->
                    val isImg = isPreviewImagePath(filePath)
                    if (isImg && imageLoader != null && resolveFileUrl != null) {
                        AsyncImage(
                            model = resolveFileUrl(filePath),
                            imageLoader = imageLoader,
                            contentDescription = filePath,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { previewPath = filePath }
                        )
                    } else {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                            modifier = Modifier.heightIn(min = 48.dp).actionSurface {
                                copyTextToClipboard(context, filePath, "已复制文件路径")
                            }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Description,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = filePath.substringAfterLast('/'),
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    fontSize = 12.5.sp,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun GestureSafeCodeBlock(
    language: String,
    code: String,
    context: Context
) {
    val hScroll = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .systemGestureExclusion()
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF10141C))
            .border(1.dp, Color(0xFF283040), RoundedCornerShape(10.dp))
            .pointerInput(Unit) {
                // Consume horizontal drag inside code block so parent swipe-to-quote or edge-back never misfires
                detectHorizontalDragGestures { change, dragAmount ->
                    val target = (hScroll.value - dragAmount).coerceIn(0f, hScroll.maxValue.toFloat())
                    if (hScroll.maxValue > 0) {
                        change.consume()
                        hScroll.dispatchRawDelta(hScroll.value - target)
                    }
                }
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF181E2A))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = language.ifBlank { "code" },
                color = Color(0xFF8B95A7),
                fontSize = 11.5.sp,
                fontFamily = FontFamily.Monospace
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .minimumInteractiveComponentSize().heightIn(min = 48.dp)
                    .actionSurface { copyTextToClipboard(context, code, "代码已复制") }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = "复制代码",
                    tint = Color(0xFFB8C1D1),
                    modifier = Modifier.size(13.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "复制",
                    color = Color(0xFFB8C1D1),
                    fontSize = 11.5.sp
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(hScroll)
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            SelectionContainer {
                Text(
                    text = code,
                    color = Color(0xFFE6EDF3),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
            }
        }
    }
}

fun copyTextToClipboard(context: Context, text: String, toastMessage: String = "已复制到剪贴板") {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText("collie", text))
    Toast.makeText(context, toastMessage, Toast.LENGTH_SHORT).show()
}
