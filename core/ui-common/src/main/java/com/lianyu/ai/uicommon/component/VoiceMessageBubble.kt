package com.lianyu.ai.uicommon.component

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lianyu.ai.common.VoiceWaveform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 语音气泡。
 *
 * - 播放交给全局 [VoicePlayer]：同一时间只播一条，滑出屏幕不会中断。
 * - 波形来自合成时保存的真实振幅（[VoiceWaveform]），播放时按进度逐条点亮；
 *   没有数据（如云端 mp3）时用按路径固定的伪波形兜底。
 * - 不再有常驻动画：只有正在播放的那一个气泡每 80ms 刷新一次进度。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun VoiceMessageBubble(
    audioPath: String,
    duration: Int,
    isUser: Boolean,
    text: String? = null,
    onPlayComplete: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val bubbleColor = if (isUser) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
    val iconColor = if (isUser) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    val waveColor = if (isUser) Color(0xFF34C759).copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f)

    val currentPath by VoicePlayer.currentPath.collectAsState()
    val globalPlaying by VoicePlayer.isPlaying.collectAsState()
    val isCurrent = currentPath == audioPath
    val isPlaying = isCurrent && globalPlaying

    // 波形数据在后台线程读
    val waveform by produceState<ByteArray?>(null, audioPath) {
        value = withContext(Dispatchers.IO) { VoiceWaveform.load(audioPath) }
    }

    var positionMs by remember { mutableIntStateOf(0) }
    LaunchedEffect(isCurrent, isPlaying) {
        if (!isCurrent) {
            positionMs = 0
        } else if (isPlaying) {
            while (true) {
                positionMs = VoicePlayer.positionMs()
                delay(80)
            }
        }
    }

    val totalMs = if (isCurrent) VoicePlayer.durationMs().takeIf { it > 0 } ?: (duration.coerceAtLeast(1) * 1000) else duration.coerceAtLeast(1) * 1000
    val progress = if (isCurrent) (positionMs.toFloat() / totalMs).coerceIn(0f, 1f) else 1f
    val barCount = (12 + duration * 3).coerceIn(16, 34)

    Column(
        modifier = modifier
            .widthIn(max = 230.dp)
            .combinedClickable(
                onClick = { VoicePlayer.toggle(audioPath, onPlayComplete) },
                onLongClick = onLongClick
            )
            .background(bubbleColor, RoundedCornerShape(16.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Start
        ) {
            Icon(
                imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = if (isPlaying) "暂停" else "播放",
                tint = iconColor,
                modifier = Modifier.size(22.dp)
            )

            Spacer(modifier = Modifier.width(4.dp))

            VoiceBars(
                bars = waveform,
                seed = audioPath.hashCode(),
                barCount = barCount,
                progress = progress,
                playedColor = waveColor,
                idleColor = waveColor.copy(alpha = 0.3f)
            )

            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = formatDuration(if (isCurrent) (totalMs / 1000).coerceAtLeast(1) else duration),
                fontSize = 12.sp,
                color = iconColor.copy(alpha = 0.7f),
                maxLines = 1
            )
        }

        // 语音转文字内容：与语音条一并展示在同一气泡内
        VoiceBubbleText(text = text, color = iconColor)
    }
}

/**
 * 语音状态气泡：和语音气泡同样的外观，语音条位置显示一行状态文字
 * （"准备说……" / "正在说话……" / "对方还在思考"），文字内容仍在下方。合成完成后由 [VoiceMessageBubble] 取代它。
 *
 * [onStatusLongClick] 作用在状态文字那一整行（和气泡一样宽，长按触发重新合成 / 停止排队）；
 * 为 null 时这一行没有任何响应；长按下面的文字部分始终是消息本身的菜单。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun VoiceStatusBubble(
    statusText: String,
    isUser: Boolean,
    text: String? = null,
    onStatusLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val bubbleColor = if (isUser) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
    val contentColor = if (isUser) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface

    Column(
        modifier = modifier
            .widthIn(max = 230.dp)
            // 气泡宽度取最宽的那个子项，这样状态行才能铺满整个气泡宽度
            .width(IntrinsicSize.Max)
            .background(bubbleColor, RoundedCornerShape(16.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        // 高度和语音条一行保持一致，状态切换为语音条时气泡不会跳动
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(24.dp)
                .then(
                    if (onStatusLongClick != null) {
                        Modifier.combinedClickable(onClick = {}, onLongClick = onStatusLongClick)
                    } else {
                        Modifier
                    }
                )
                .padding(start = 4.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Text(
                text = statusText,
                fontSize = 13.sp,
                color = contentColor.copy(alpha = 0.8f),
                maxLines = 1
            )
        }
        VoiceBubbleText(text = text, color = contentColor)
    }
}

/** 气泡里语音下方的文字内容（语音转文字 / 合成中的原文）。 */
@Composable
private fun ColumnScope.VoiceBubbleText(text: String?, color: Color) {
    if (!text.isNullOrBlank()) {
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = text,
            fontSize = 15.sp,
            lineHeight = 20.sp,
            color = color
        )
    }
}

@Composable
private fun VoiceBars(
    bars: ByteArray?,
    seed: Int,
    barCount: Int,
    progress: Float,
    playedColor: Color,
    idleColor: Color
) {
    Canvas(modifier = Modifier.width((barCount * 4).dp).height(24.dp)) {
        val slot = size.width / barCount
        val barWidth = slot * 0.62f
        for (i in 0 until barCount) {
            val amplitude = amplitudeAt(bars, seed, i, barCount)
            val barHeight = size.height * (0.18f + 0.82f * amplitude)
            val x = slot * i + (slot - barWidth) / 2f
            val y = (size.height - barHeight) / 2f
            val played = (i + 1).toFloat() / barCount <= progress + 0.0001f
            drawRoundRect(
                color = if (played) playedColor else idleColor,
                topLeft = Offset(x, y),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
            )
        }
    }
}

/** 第 i 根条的高度（0..1）：优先用真实波形，没有就用按 seed 固定的伪随机值。 */
private fun amplitudeAt(bars: ByteArray?, seed: Int, i: Int, barCount: Int): Float {
    if (bars != null && bars.isNotEmpty()) {
        val from = i * bars.size / barCount
        val to = ((i + 1) * bars.size / barCount).coerceAtLeast(from + 1).coerceAtMost(bars.size)
        var max = 0
        for (k in from until to) {
            val v = bars[k].toInt() and 0xFF
            if (v > max) max = v
        }
        return max / 255f
    }
    val h = (seed xor (i * 0x45d9f3b)) * 0x2c1b3c6d
    return 0.25f + 0.6f * (((h ushr 16) and 0xFF) / 255f)
}

private fun formatDuration(seconds: Int): String {
    return if (seconds < 60) "${seconds}\"" else "${seconds / 60}'${seconds % 60}\""
}
