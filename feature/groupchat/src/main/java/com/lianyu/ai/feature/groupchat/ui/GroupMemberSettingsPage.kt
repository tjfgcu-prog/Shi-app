package com.lianyu.ai.feature.groupchat.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lianyu.ai.common.GroupMemberProfile
import com.lianyu.ai.database.model.CompanionEntity
import com.lianyu.ai.feature.groupchat.GroupChatViewModel

/**
 * 群成员在这个群里的设定页（全屏，盖在「聊天信息」上）。
 *
 * 性格、说话风格、背景、系统提示词是建群时从单聊复制来的，在这里改只影响这个群，不影响单聊；
 * 「对用户的想法」是群聊独有的。名字、头像仍然跟着单聊角色。
 */
@Composable
fun GroupMemberSettingsPage(
    companion: CompanionEntity,
    viewModel: GroupChatViewModel,
    onDismiss: () -> Unit
) {
    BackHandler(onBack = onDismiss)

    // 打开时取一次当前设定（没有就先从单聊复制），取到之前表单为空、保存不可用
    var loaded by remember(companion.id) { mutableStateOf<GroupMemberProfile?>(null) }
    LaunchedEffect(companion.id) { loaded = viewModel.loadMemberProfile(companion) }

    var personality by remember(loaded) { mutableStateOf(loaded?.personality.orEmpty()) }
    var speakingStyle by remember(loaded) { mutableStateOf(loaded?.speakingStyle.orEmpty()) }
    var backstory by remember(loaded) { mutableStateOf(loaded?.backstory.orEmpty()) }
    var systemPrompt by remember(loaded) { mutableStateOf(loaded?.systemPrompt.orEmpty()) }
    var attitude by remember(loaded) { mutableStateOf(loaded?.attitudeToUser.orEmpty()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.statusBars)
            .imePadding()
    ) {
        // 顶部栏：取消 / 标题 / 保存
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "取消",
                fontSize = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clickable(onClick = onDismiss).padding(4.dp)
            )
            Text(
                "${companion.name} 的群内设定",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                "保存",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (loaded != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                modifier = Modifier
                    .clickable(enabled = loaded != null) {
                        viewModel.saveMemberProfile(
                            companion.id,
                            GroupMemberProfile(
                                personality = personality.trim(),
                                speakingStyle = speakingStyle.trim(),
                                backstory = backstory.trim(),
                                systemPrompt = systemPrompt.trim(),
                                attitudeToUser = attitude.trim()
                            )
                        )
                        onDismiss()
                    }
                    .padding(4.dp)
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                "这里的设定只在这个群里生效，和单聊里的互不影响。名字和头像仍然跟着单聊角色。",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            SettingField("性格", personality, { personality = it.take(GroupMemberProfile.PERSONALITY_MAX) },
                GroupMemberProfile.PERSONALITY_MAX, minLines = 3, placeholder = "如：活泼开朗，爱开玩笑")
            SettingField("说话风格", speakingStyle, { speakingStyle = it.take(GroupMemberProfile.SPEAKING_STYLE_MAX) },
                GroupMemberProfile.SPEAKING_STYLE_MAX, minLines = 2, placeholder = "如：口语化，爱用语气词")
            SettingField("背景", backstory, { backstory = it.take(GroupMemberProfile.BACKSTORY_MAX) },
                GroupMemberProfile.BACKSTORY_MAX, minLines = 3, placeholder = "如：和用户是大学同学")
            SettingField("系统提示词", systemPrompt, { systemPrompt = it.take(GroupMemberProfile.SYSTEM_PROMPT_MAX) },
                GroupMemberProfile.SYSTEM_PROMPT_MAX, minLines = 4,
                placeholder = "填了之后，这个角色在群里只按这段提示词说话，不再用上面的性格、风格、背景")
            SettingField("对用户的想法", attitude, { attitude = it.take(GroupMemberProfile.ATTITUDE_MAX) },
                GroupMemberProfile.ATTITUDE_MAX, minLines = 3, placeholder = "如：把用户当成最好的朋友，偶尔会吐槽")

            Spacer(modifier = Modifier.height(32.dp))
        }
    }
}

@Composable
private fun SettingField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    max: Int,
    minLines: Int,
    placeholder: String
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(label) },
            placeholder = { Text(placeholder, fontSize = 13.sp) },
            minLines = minLines,
            supportingText = { Text("${value.length}/$max") },
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = MaterialTheme.colorScheme.primary,
                unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                focusedLabelColor = MaterialTheme.colorScheme.primary
            )
        )
    }
}
