package com.lianyu.ai.feature.settings.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lianyu.ai.uicommon.theme.PetalPrimary
import com.lianyu.ai.uicommon.theme.PetalSurfaceContainer

/**
 * AI 页顶部的「云端或本地」开关：左本地、右云端，默认本地。
 * 只决定聊天走哪条路和下面显示哪一页，拨动它不会加载或卸载本地模型。
 */
@Composable
internal fun AiModeSwitchCard(
    isLocal: Boolean,
    onModeChange: (Boolean) -> Unit,
    textPrimaryColor: Color,
    textSecondaryColor: Color
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 20.dp, vertical = 16.dp)
    ) {
        Text(
            text = "云端或本地",
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = textPrimaryColor
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = if (isLocal) "对话使用手机上的本地模型" else "对话使用云端 API",
            fontSize = 12.sp,
            color = textSecondaryColor
        )
        Spacer(modifier = Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "本地",
                fontSize = 15.sp,
                fontWeight = if (isLocal) FontWeight.SemiBold else FontWeight.Normal,
                color = if (isLocal) PetalPrimary else textSecondaryColor,
                modifier = Modifier.clickable { onModeChange(true) }
            )
            Spacer(modifier = Modifier.width(12.dp))
            // 开关关=左=本地，开=右=云端
            Switch(
                checked = !isLocal,
                onCheckedChange = { cloud -> onModeChange(!cloud) },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = PetalPrimary,
                    uncheckedThumbColor = Color.White,
                    uncheckedTrackColor = PetalPrimary.copy(alpha = 0.5f),
                    uncheckedBorderColor = Color.Transparent
                )
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = "云端",
                fontSize = 15.sp,
                fontWeight = if (!isLocal) FontWeight.SemiBold else FontWeight.Normal,
                color = if (!isLocal) PetalPrimary else textSecondaryColor,
                modifier = Modifier.clickable { onModeChange(false) }
            )
        }
    }
}

/**
 * 云端页里的「对话上下文条数」和「建议设置」两张卡片
 * （原来在总设置的「上下文记忆」页里，现在并入云端页）。
 */
@Composable
internal fun CloudContextCards(
    contextLimit: Int,
    onContextLimitChange: (Int) -> Unit,
    textPrimaryColor: Color,
    textSecondaryColor: Color
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(20.dp)
        ) {
            Text(
                text = "对话上下文条数",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = textPrimaryColor
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "设置每次发给云端模型的最近聊天条数。数值越大，对方越能接上之前的对话，但也会消耗更多 token。",
                fontSize = 13.sp,
                color = textSecondaryColor,
                lineHeight = 20.sp
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "当前: $contextLimit 条",
                fontSize = 13.sp,
                color = PetalPrimary,
                fontWeight = FontWeight.Medium
            )
            Spacer(modifier = Modifier.height(12.dp))

            OutlinedTextField(
                value = contextLimit.toString(),
                onValueChange = { text ->
                    val num = text.toIntOrNull()
                    if (num != null) onContextLimitChange(num)
                },
                label = { Text("条数 (1-10000)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = PetalPrimary,
                    unfocusedBorderColor = PetalSurfaceContainer,
                    focusedLabelColor = PetalPrimary
                ),
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(12.dp))

            Slider(
                value = contextLimit.toFloat().coerceIn(1f, 500f),
                onValueChange = { onContextLimitChange(it.toInt()) },
                valueRange = 1f..500f,
                steps = 0,
                colors = SliderDefaults.colors(
                    thumbColor = PetalPrimary,
                    activeTrackColor = PetalPrimary,
                    inactiveTrackColor = PetalSurfaceContainer
                ),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("1", fontSize = 11.sp, color = textSecondaryColor)
                Text("500", fontSize = 11.sp, color = textSecondaryColor)
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "滑块快速调节 1-500，输入框可精确设置 1-10000",
                fontSize = 11.sp,
                color = textSecondaryColor
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(20.dp)
        ) {
            Text(
                text = "建议设置",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = textPrimaryColor
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "• 普通聊天: 12-50 条\n• 长篇剧情、扮演: 100-200 条\n• 支持超长上下文的模型: 可以设得更高，最多 10000 条",
                fontSize = 12.sp,
                color = textSecondaryColor,
                lineHeight = 20.sp
            )
        }
    }
}
