package com.lianyu.ai.feature.chat.ui.screen

import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.Popup
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.Surface
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons

import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material3.Icon

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset


import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke

import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage

import com.lianyu.ai.common.StickerManager
import com.lianyu.ai.database.model.ChatMessage
import com.lianyu.ai.database.model.CompanionEntity as CompanionModel
import com.lianyu.ai.database.model.MessageType
import com.lianyu.ai.uicommon.component.CompanionAvatar
import com.lianyu.ai.uicommon.component.UserAvatar
import com.lianyu.ai.uicommon.component.VoiceMessageBubble
import com.lianyu.ai.uicommon.component.VoiceStatusBubble
import com.lianyu.ai.feature.chat.voice.VoiceSynthState
import com.lianyu.ai.feature.chat.voice.VoiceSynthStatus
import com.lianyu.ai.uicommon.theme.AdaptiveSizing

import android.net.Uri
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource

import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext


@Composable
fun ReasoningBubble(
    reasoningText: String,
    adaptiveSizing: AdaptiveSizing
) {
    var expanded by remember { mutableStateOf(false) }
    val bgColor = MaterialTheme.colorScheme.surfaceVariant
    val textColor = MaterialTheme.colorScheme.onSurfaceVariant

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.Bottom
    ) {
        Spacer(modifier = Modifier.width(adaptiveSizing.avatarSize + 8.dp))
        Column {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(adaptiveSizing.cornerRadius))
                    .background(bgColor)
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Column {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable { expanded = !expanded }
                    ) {
                        Text(
                            text = if (expanded) "思考中 ▼" else "已思考 ▶",
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                            color = textColor
                        )
                    }
                    if (expanded) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = reasoningText,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 12.sp,
                                lineHeight = 16.sp
                            ),
                            color = textColor
                        )
                    }
                }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
fun ChatBubble(
    message: ChatMessage,
    companionData: CompanionModel?,
    isUser: Boolean,
    userAvatar: String?,
    userName: String,
    
    onRecall: ((ChatMessage) -> Unit)? = null,
    onRegenerate: ((ChatMessage) -> Unit)? = null,
    /** 文字排队或生成期间为 false：长按菜单打不开（语音状态的长按不受影响） */
    menuEnabled: Boolean = true,
    onEditMessage: ((ChatMessage, String) -> Unit)? = null,
    /** 自己最新发的那条下面没有回复时给：菜单里多一个"重试" */
    onRetry: ((ChatMessage) -> Unit)? = null,
    onRetryVoice: ((ChatMessage) -> Unit)? = null,
    onCancelQueuedVoice: ((ChatMessage) -> Unit)? = null,
    adaptiveSizing: AdaptiveSizing,
    isDarkTheme: Boolean
) {
    var showMenu by remember { mutableStateOf(false) }
    var showEditDialog by remember { mutableStateOf(false) }
    var editText by remember { mutableStateOf("") }
    // 这条消息的语音状态：排队中"准备说……"，合成中"正在说话……"，失败/超时/中断"对方还在思考"，没有记录则正常显示
    val voiceSynthStates = VoiceSynthState.states.collectAsState()
    val voiceSynth by remember(message.id) { derivedStateOf { voiceSynthStates.value[message.id] } }
    // 排队中/合成中的消息不能编辑（编辑会触发重新合成，和正在进行的合成冲突）
    val voiceBusy = voiceSynth == VoiceSynthStatus.WAITING || voiceSynth == VoiceSynthStatus.SYNTHESIZING
    val isVoiceMessage = message.content.startsWith("[语音]") || message.type == MessageType.VOICE
    // 可编辑：语音消息，或普通文字消息（表情包 "[xxx]" 和图片不可编辑）
    val canEditMessage = isVoiceMessage ||
        (message.type == MessageType.TEXT && !(message.content.startsWith("[") && message.content.endsWith("]")))
    // 哪些回调不为空由聊天页决定：只有最新一轮给
    val menuItems = buildList {
        if (onEditMessage != null && canEditMessage && !voiceBusy) add(BubbleMenuItem("编辑", Icons.Outlined.Edit) {
            editText = if (isVoiceMessage) {
                com.lianyu.ai.common.VoiceMessageCodec.extractText(message.content).orEmpty()
            } else {
                message.content
            }
            showEditDialog = true
        })
        if (onRetry != null) add(BubbleMenuItem("重试", Icons.Outlined.Replay) { onRetry(message) })
        if (onRegenerate != null) add(BubbleMenuItem("重新生成", Icons.Outlined.Refresh) { onRegenerate(message) })
        if (onRecall != null) add(BubbleMenuItem("撤回", Icons.Outlined.DeleteOutline) { onRecall(message) })
    }
    val hasLongPressMenu = menuEnabled && menuItems.isNotEmpty()
    // 菜单开着时对方开始追问（或别的生成）：直接关掉，之后不会自己弹回来
    LaunchedEffect(hasLongPressMenu) {
        if (!hasLongPressMenu) showMenu = false
    }

    // 长按语音条位置的状态文字：失败 → 重新合成；排队中 → 停止排队；正在合成 → 不响应
    fun voiceStatusLongClick(status: VoiceSynthStatus): (() -> Unit)? = when (status) {
        VoiceSynthStatus.FAILED -> onRetryVoice?.let { callback -> { callback(message) } }
        VoiceSynthStatus.WAITING -> onCancelQueuedVoice?.let { callback -> { callback(message) } }
        VoiceSynthStatus.SYNTHESIZING -> null
    }

    val isEmptyContent = message.content.isBlank() && message.type != MessageType.IMAGE &&
            !(message.content.startsWith("[") && message.content.endsWith("]"))
    if (isEmptyContent) return

    val userBubbleColor = MaterialTheme.colorScheme.primary
    val aiBubbleColor = MaterialTheme.colorScheme.surfaceVariant
    val aiBorderColor = MaterialTheme.colorScheme.outline

    Box {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (hasLongPressMenu) Modifier.combinedClickable(
                        onClick = {},
                        onLongClick = { showMenu = true }
                    ) else Modifier
                ),
            horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
            verticalAlignment = Alignment.Bottom
        ) {
        if (!isUser) {
        CompanionAvatar(
            avatarUrl = companionData?.avatarUrl,
            name = companionData?.name,
            size = adaptiveSizing.avatarSize
        )
            Spacer(modifier = Modifier.width(8.dp))
        }

        Column(horizontalAlignment = if (isUser) Alignment.End else Alignment.Start) {
            val systemTags = setOf("语音", "图片", "视频", "文件", "位置", "红包", "转账")
            val isStickerMessage = message.content.startsWith("[") && message.content.endsWith("]") &&
                    message.content.removeSurrounding("[", "]") !in systemTags
            val displayContent = if (!isUser) {
                message.content
                    .replace(Regex("^\\s*\\[(?:角色\\d+|[^\\[\\]]+?)\\]\\s*"), "")
                    .replace(Regex("(?is)<think[^>]*>[\\s\\S]*?</think\\s*>"), "")
                    .replace(Regex("(?m)^enc:\\S+$"), "")
                    .replace(Regex("\\n{2,}"), "\n")
                    .trim()
            } else {
                message.content
            }
            val synthStatus = voiceSynth
            if (isStickerMessage) {
                StickerMessageBubble(
                    stickerName = message.content.removeSurrounding("[", "]")
                )
            } else if (message.content.startsWith("[语音]") || (message.type == MessageType.VOICE)) {
                val voiceDuration = com.lianyu.ai.common.VoiceMessageCodec.extractDuration(message.content)
                val voiceText = com.lianyu.ai.common.VoiceMessageCodec.extractText(message.content)
                val ctx = LocalContext.current
                val voicePath = message.linkString.ifBlank {
                    java.io.File(ctx.cacheDir, "voice_${message.id}.m4a").absolutePath
                }
                // 语音文件不在了（被清理）：按失败处理，显示"对方还在思考"，长按可重新合成
                val voiceFileExists by produceState(true, voicePath) {
                    value = withContext(Dispatchers.IO) { java.io.File(voicePath).exists() }
                }
                val voiceStatus = synthStatus
                    ?: if (!isUser && !voiceFileExists) VoiceSynthStatus.FAILED else null
                if (voiceStatus != null) {
                    VoiceStatusBubble(
                        statusText = voiceStatusText(voiceStatus),
                        isUser = isUser,
                        text = voiceText,
                        onStatusLongClick = voiceStatusLongClick(voiceStatus)
                    )
                } else {
                    VoiceMessageBubble(
                        audioPath = voicePath,
                        duration = voiceDuration,
                        isUser = isUser,
                        text = voiceText,
                        onLongClick = if (hasLongPressMenu) ({ showMenu = true }) else null
                    )
                }
            } else if (!isUser && synthStatus != null) {
                // 回复还是纯文字，语音在排队/合成/失败：语音条位置显示状态
                VoiceStatusBubble(
                    statusText = voiceStatusText(synthStatus),
                    isUser = false,
                    text = displayContent,
                    onStatusLongClick = voiceStatusLongClick(synthStatus)
                )
            } else if (message.type == MessageType.IMAGE) {
                val imageFile = java.io.File(message.linkString.ifBlank { message.content })
                val mediaContext = LocalContext.current
                var displayFile by remember(imageFile.absolutePath) { mutableStateOf<java.io.File?>(null) }
                LaunchedEffect(imageFile.absolutePath) {
                    displayFile = withContext(Dispatchers.IO) {
                        com.lianyu.ai.common.EncryptedFileHelper.decryptToPlainCache(mediaContext, imageFile)
                    }
                }
                if (displayFile != null) {
                    AsyncImage(
                        model = displayFile,
                        contentDescription = "图片",
                        modifier = Modifier
                            .widthIn(max = 220.dp)
                            .heightIn(max = 280.dp)
                            .clip(RoundedCornerShape(12.dp)),
                        contentScale = ContentScale.Fit
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .widthIn(max = 200.dp)
                            .clip(RoundedCornerShape(adaptiveSizing.cornerRadius))
                            .background(if (isUser) userBubbleColor else aiBubbleColor)
                            .padding(horizontal = 16.dp, vertical = 24.dp)
                    ) {
                        Text(
                            text = "📷 图片",
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (isUser) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            } else if (isUser) {
                Box(
                    modifier = Modifier
                        .widthIn(max = 260.dp * adaptiveSizing.messageBubbleMaxWidthRatio / 0.75f)
                        .clip(RoundedCornerShape(adaptiveSizing.cornerRadius))
                        .background(userBubbleColor)
                        .padding(horizontal = adaptiveSizing.chatBubblePaddingHorizontal, vertical = adaptiveSizing.chatBubblePaddingVertical)
                ) {
                    Text(
                        text = message.content,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = adaptiveSizing.fontSizeBody.sp,
                            lineHeight = (adaptiveSizing.fontSizeBody * 1.5).sp
                        ),
                        color = MaterialTheme.colorScheme.onPrimary,
                        softWrap = true
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .widthIn(max = 260.dp * adaptiveSizing.messageBubbleMaxWidthRatio / 0.75f)
                        .clip(RoundedCornerShape(adaptiveSizing.cornerRadius))
                        .background(aiBubbleColor)
                        .then(
                            if (isDarkTheme) Modifier else Modifier.drawBehind {
                                drawRoundRect(
                                    color = aiBorderColor,
                                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(adaptiveSizing.cornerRadius.toPx(), adaptiveSizing.cornerRadius.toPx()),
                                    style = Stroke(width = 0.8f)
                                )
                            }
                        )
                        .padding(horizontal = adaptiveSizing.chatBubblePaddingHorizontal, vertical = adaptiveSizing.chatBubblePaddingVertical)
                ) {
                    Text(
                        text = displayContent,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = adaptiveSizing.fontSizeBody.sp,
                            lineHeight = (adaptiveSizing.fontSizeBody * 1.5).sp
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        softWrap = true
                    )
                }
            }
            // 放在气泡这一列里，菜单就以气泡为锚点弹出
            if (showMenu && hasLongPressMenu) {
                BubbleMenu(items = menuItems, alignEnd = isUser, onDismiss = { showMenu = false })
            }
        }

        if (isUser) {
            Spacer(modifier = Modifier.width(8.dp))
            UserAvatar(
                avatarUrl = userAvatar,
                name = userName,
                size = adaptiveSizing.avatarSize
            )
        }

        if (showEditDialog) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { showEditDialog = false },
                title = { Text("编辑这条消息") },
                text = {
                    androidx.compose.material3.OutlinedTextField(
                        value = editText,
                        onValueChange = { editText = it },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                        maxLines = 8
                    )
                },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = {
                        showEditDialog = false
                        onEditMessage?.invoke(message, editText)
                    }) { Text("确定") }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(onClick = { showEditDialog = false }) { Text("取消") }
                }
            )
        }
    }
}
}

private class BubbleMenuItem(val label: String, val icon: ImageVector, val onClick: () -> Unit)

/** 菜单放在气泡正下方、靠气泡自己那一侧；下面放不下（贴着屏幕底）才放到上面。 */
private class BubbleMenuPosition(private val alignEnd: Boolean, private val gapPx: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset {
        val x = (if (alignEnd) anchorBounds.right - popupContentSize.width else anchorBounds.left)
            .coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
        val below = anchorBounds.bottom + gapPx
        val y = if (below + popupContentSize.height <= windowSize.height) below
        else (anchorBounds.top - gapPx - popupContentSize.height).coerceAtLeast(0)
        return IntOffset(x, y)
    }
}

/** 长按气泡弹出的一排小按钮。 */
@Composable
private fun BubbleMenu(items: List<BubbleMenuItem>, alignEnd: Boolean, onDismiss: () -> Unit) {
    val gapPx = with(LocalDensity.current) { 4.dp.roundToPx() }
    Popup(
        popupPositionProvider = remember(alignEnd, gapPx) { BubbleMenuPosition(alignEnd, gapPx) },
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true)
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 4.dp,
            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
        ) {
            Row(modifier = Modifier.padding(horizontal = 4.dp)) {
                items.forEach { item ->
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .clickable {
                                onDismiss()
                                item.onClick()
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = item.icon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(text = item.label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
    }
}

/**
 * 表情包消息显示 - 类似微信，无气泡框包裹，直接显示图片
 */
@Composable
fun StickerMessageBubble(
    stickerName: String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var bitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }

    LaunchedEffect(stickerName) {
        val manager = StickerManager.getInstance(context)
        var sticker = manager.findStickerByDescriptionExact(stickerName)
        if (sticker == null && !stickerName.endsWith(".png")) {
            sticker = manager.findStickerByDescriptionExact("$stickerName.png")
        }
        if (sticker == null) {
            sticker = manager.findStickerByDescription(stickerName)
        }
        if (sticker != null) {
            bitmap = manager.loadStickerBitmap(sticker.path)
        } else {
            val importedDir = java.io.File(context.filesDir, "stickers/imported")
            val possibleFiles = listOf(
                "$stickerName.png", "$stickerName.jpg", "$stickerName.jpeg",
                "$stickerName.gif", "$stickerName.webp",
                "sticker_$stickerName.png"
            )
            for (fileName in possibleFiles) {
                val file = java.io.File(importedDir, fileName)
                if (file.exists()) {
                    bitmap = android.graphics.BitmapFactory.decodeFile(file.absolutePath)
                    break
                }
            }
            if (bitmap == null) {
                try {
                    context.assets.list("stickers")?.filter { it.equals("$stickerName.png", ignoreCase = true) || it.equals(stickerName, ignoreCase = true) }?.firstOrNull()?.let {
                        context.assets.open("stickers/$it").use { stream ->
                            bitmap = android.graphics.BitmapFactory.decodeStream(stream)
                        }
                    }
                } catch (_: Exception) {}
            }
        }
    }

    if (bitmap != null) {
        Image(
            bitmap = bitmap!!.asImageBitmap(),
            contentDescription = stickerName,
            modifier = modifier
                .sizeIn(maxWidth = 140.dp, maxHeight = 140.dp)
                .width(120.dp)
                .height(120.dp),
            contentScale = ContentScale.Fit
        )
    } else {
        Box(
            modifier = modifier.size(120.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "🎨",
                fontSize = 32.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Copy URI content to app cache directory and return the file path
 */
internal fun copyUriToCache(context: android.content.Context, uri: Uri): String? {
    return try {
        val inputStream = context.contentResolver.openInputStream(uri) ?: return null
        val fileName = "sticker_import_${System.currentTimeMillis()}.zip"
        val cacheFile = java.io.File(context.cacheDir, fileName)
        inputStream.use { input ->
            cacheFile.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        cacheFile.absolutePath
    } catch (e: Exception) {
        e.printStackTrace()
        null
    }
}

/**
 * Copy URI content to app cache directory, encrypting it at rest.
 * Used for user photo sends (private content) — unlike
 * [copyUriToCache] which is only used for transient sticker-pack zips.
 */
internal fun copyMediaUriToEncryptedCache(context: android.content.Context, uri: Uri): String? {
    return try {
        val inputStream = context.contentResolver.openInputStream(uri) ?: return null
        val extension = when (context.contentResolver.getType(uri)) {
            "image/png" -> "png"
            "image/jpeg" -> "jpg"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            
            else -> "tmp"
        }
        val destFile = java.io.File(context.cacheDir, "media_${System.currentTimeMillis()}.$extension")
        val ok = com.lianyu.ai.common.EncryptedFileHelper.encrypt(context, inputStream, destFile)
        if (ok) destFile.absolutePath else null
    } catch (e: Exception) {
        e.printStackTrace()
        null
    }
}

/**
 * NestedScrollConnection that prevents horizontal scroll events from propagating
 * to the parent when the user is primarily scrolling vertically.
 * This stops accidental side-swipes (system back gesture, ViewPager) during chat scrolling.
 */
@Composable
internal fun rememberHorizontalSwipeGuard(): NestedScrollConnection {
    return remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                // 正在垂直滚动时，消费父容器的横向滚动事件
                // 防止横向手势触发系统返回或 ViewPager 切换
                return if (abs(available.y) > abs(available.x)) {
                    Offset(available.x, 0f) // 消费横向，放行纵向
                } else {
                    Offset.Zero
                }
            }
        }
    }
}

/** 语音条位置的状态文字。 */
private fun voiceStatusText(status: VoiceSynthStatus): String = when (status) {
    VoiceSynthStatus.WAITING -> "准备说……"
    VoiceSynthStatus.SYNTHESIZING -> "正在说话……"
    VoiceSynthStatus.FAILED -> "对方还在思考"
}
