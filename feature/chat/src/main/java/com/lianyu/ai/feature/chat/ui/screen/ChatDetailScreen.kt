package com.lianyu.ai.feature.chat.ui.screen

import android.app.Application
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars

import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape

import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack


import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.OutlinedTextField

import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import kotlinx.coroutines.flow.first

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage

import com.lianyu.ai.feature.chat.data.ChatDetailSettingsStore
import com.lianyu.ai.network.tts.CrispAsrTtsEngine
import com.lianyu.ai.common.AppSettingsStore
import com.lianyu.ai.common.UserSelfProfile
import com.lianyu.ai.database.repository.UserRepository
import com.lianyu.ai.domain.ServiceRegistry
import com.lianyu.ai.feature.chat.ui.viewmodel.ChatViewModel
import com.lianyu.ai.feature.chat.ui.viewmodel.ChatViewModelFactory
import com.lianyu.ai.uicommon.component.ChatBackgroundPickerDialog
import com.lianyu.ai.uicommon.component.getChatBackgroundKey


@Composable
fun ChatDetailScreen(
    companionId: Long,
    onNavigateBack: () -> Unit,
    // 传入聊天页的 ViewModelStoreOwner 即可复用同一个 ChatViewModel，
    // 避免打开详情页时再整套创建一遍（Room 监听、消息消费协程、用户资料等）
    chatViewModelStoreOwner: androidx.lifecycle.ViewModelStoreOwner? = null
) {
    val context = LocalContext.current
    val store = remember { ChatDetailSettingsStore(context) }
    val scope = rememberCoroutineScope()
    val viewModel: ChatViewModel = viewModel(
        viewModelStoreOwner = chatViewModelStoreOwner
            ?: checkNotNull(androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner.current),
        factory = ChatViewModelFactory(context.applicationContext as Application, companionId)
    )
    val companionData by viewModel.companionData.collectAsState()
    val previewingVoice by viewModel.previewingVoice.collectAsState()
    val isLocalMode by viewModel.isLocalMode.collectAsState()
    // 数据流要 remember：写在 collectAsState 里每次重组都会换一个新的流，旧的被取消、新的重新去读文件
    val settingsFlow = remember(companionId) { store.settingsFlow(companionId) }
    val settings by settingsFlow.collectAsState(initial = com.lianyu.ai.feature.chat.data.CompanionChatDetailSettings())
    val appSettingsStore = remember { AppSettingsStore(context) }
    val innerThoughtFlow = remember(companionId) { appSettingsStore.innerThoughtEnabledFlow(companionId) }
    val innerThoughtEnabled by innerThoughtFlow.collectAsState(initial = false)
    // 全局 AI 模式：本地模式没有表情包功能，详情页不显示「表情包」设置
    val aiModeLocal by appSettingsStore.aiModeLocalFlow.collectAsState(initial = true)

    // 当前语音引擎：只有「本地漫剧女声」才有音色编号可选，Breeze/系统/云端都没有
    val ttsProvider = remember { com.lianyu.ai.network.tts.TtsService.getInstance(context).getCurrentProvider() }
    // 正在用 Breeze 语音回复时，"消息合并"开关自动打开并锁定（整条回复合成一次，比逐句合成快很多）
    val breezeVoice = remember { viewModel.isBreezeVoiceReply() }

    // 当前本地语音模型的最大音色编号（用于音色滑块范围）
    val maxSid by androidx.compose.runtime.produceState(0) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val prefs = com.lianyu.ai.network.tts.LocalTtsPreferences(context)
                com.lianyu.ai.network.tts.LocalTtsCatalog.findById(prefs.selectedModelId.first()).numSpeakers - 1
            }.getOrDefault(0)
        }.coerceAtLeast(0)
    }

    var showBgPicker by remember { mutableStateOf(false) }
    var showBlockConfirm by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }
    

    val scrollState = rememberScrollState()

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(modifier = Modifier.fillMaxSize().verticalScroll(scrollState)) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(horizontal = 8.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onNavigateBack, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = MaterialTheme.colorScheme.onBackground)
                }
                Text(
                    text = "聊天详情",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f)
                )
            }

            // Companion info card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier.size(72.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    if (companionData?.avatarUrl != null) {
                        AsyncImage(
                            model = companionData?.avatarUrl,
                            contentDescription = companionData?.name,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Text(
                            text = companionData?.name?.firstOrNull()?.toString() ?: "?",
                            fontSize = 28.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = companionData?.name ?: "",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (!companionData?.personality.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = companionData?.personality ?: "",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp),
                        maxLines = 3,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                    )
                }
                // Status tags
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    if (settings.blocked) {
                        StatusTag("已拉黑", Color(0xFFFF3B30))
                    } else if (settings.doNotDisturbEnabled) {
                        StatusTag("免打扰", Color(0xFFFF9500))
                    } else if (!settings.proactiveEnabled) {
                        StatusTag("主动消息关闭", MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        StatusTag("正常", Color(0xFF34C759))
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Chat appearance section
            SectionTitle("聊天外观")
            SettingsCard {
                SettingsRow(title = "当前聊天背景", subtitle = backgroundName(settings.backgroundKey, context)) {
                    showBgPicker = true
                }
                HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                SettingsToggleRow(
                    title = "使用全局背景",
                    checked = settings.useGlobalBackground,
                    onCheckedChange = { checked ->
                        scope.launch {
                            store.updateSettings(companionId) { it.copy(useGlobalBackground = checked) }
                        }
                    }
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Proactive message section
            SectionTitle("主动消息")
            SettingsCard {
                SettingsToggleRow(
                    title = "允许主动发消息",
                    subtitle = "没有聊天时，每 60 分钟有 70% 概率触发" +
                        if (isLocalMode) "\n本地模式下，需开着本地模型且 App 在后台没被划掉，才会发" else "",
                    checked = settings.proactiveEnabled,
                    onCheckedChange = { checked ->
                        scope.launch {
                            store.updateSettings(companionId) { it.copy(proactiveEnabled = checked) }
                        }
                    }
                )
                HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                
                SettingsToggleRow(
                    title = "允许主动开启新话题",
                    checked = settings.allowNewTopic,
                    onCheckedChange = { checked ->
                        scope.launch {
                            store.updateSettings(companionId) { it.copy(allowNewTopic = checked) }
                        }
                    }
                )
                HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                SettingsToggleRow(
                    title = "允许深夜消息",
                    checked = settings.allowLateNightMessage,
                    onCheckedChange = { checked ->
                        scope.launch {
                            store.updateSettings(companionId) { it.copy(allowLateNightMessage = checked) }
                        }
                    }
                )
                // 本地模式不发连续追问（本地模型一次只能算一条，追问会拖慢正式回复），不显示这个开关
                if (!aiModeLocal) {
                    HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    SettingsToggleRow(
                        title = "允许连续追问",
                        checked = settings.allowFollowUpMessage,
                        onCheckedChange = { checked ->
                            scope.launch {
                                store.updateSettings(companionId) { it.copy(allowFollowUpMessage = checked) }
                            }
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Dialogue style section
            SectionTitle("对话风格")
            SettingsCard {
                SettingsToggleRow(
                    title = "心理活动描写",
                    subtitle = if (innerThoughtEnabled) "已开启 - AI 回复中可能包含括号内的心理活动" else "已关闭 - AI 不会输出括号内的心理活动",
                    checked = innerThoughtEnabled,
                    onCheckedChange = { checked ->
                        scope.launch { appSettingsStore.setInnerThoughtEnabled(companionId, checked) }
                    }
                )
                HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                SettingsToggleRow(
                    title = "消息合并",
                    subtitle = if (breezeVoice) {
                        "使用 Breeze 语音时自动开启：整条回复合成一次语音，比逐句合成快很多"
                    } else {
                        "开启后，AI 的回复不再拆成多个气泡，内容不变，全部放在一个气泡里"
                    },
                    checked = settings.mergeMessages || breezeVoice,
                    enabled = !breezeVoice,
                    onCheckedChange = { checked ->
                        scope.launch {
                            store.updateSettings(companionId) { it.copy(mergeMessages = checked) }
                        }
                    }
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Sticker section（云端模式才有；本地模式整段不显示）
            if (!aiModeLocal) {
                SectionTitle("表情包")
                SettingsCard {
                    SettingsSliderRow(
                        title = "AI发送表情包概率",
                        subtitle = "${settings.stickerProbability}%",
                        value = settings.stickerProbability / 100f,
                        onValueChange = { value ->
                            scope.launch {
                                store.updateSettings(companionId) { it.copy(stickerProbability = (value * 100).toInt()) }
                            }
                        }
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))
            }

            // 这个角色眼中的我：开=该角色用自己填的补充说明（完全替代「我的信息」里的，不影响其他角色）；
            // 关=用「我的信息」里的。名字、性别、年龄、体型永远用「我的信息」。
            val userRepository = remember { ServiceRegistry.get(UserRepository::class.java) }
            if (userRepository != null) {
                var selfViewEnabled by remember(companionId) { mutableStateOf(userRepository.isCompanionSelfViewEnabled(companionId)) }
                var selfViewNote by remember(companionId) { mutableStateOf(userRepository.getCompanionSelfNote(companionId)) }
                SectionTitle("这个角色眼中的我")
                SettingsCard {
                    SettingsToggleRow(
                        title = "这个角色眼中的我",
                        subtitle = if (selfViewEnabled) {
                            "已开启：这个角色只看下面这份补充说明，不再看「我的信息」里的补充说明。名字、性别、年龄、体型仍用「我的信息」"
                        } else {
                            "开启后，这个角色可以有自己的补充说明；关闭时用「我的信息」里的补充说明"
                        },
                        checked = selfViewEnabled,
                        onCheckedChange = { v ->
                            selfViewEnabled = v
                            userRepository.setCompanionSelfViewEnabled(companionId, v)
                        }
                    )
                    if (selfViewEnabled) {
                        OutlinedTextField(
                            value = selfViewNote,
                            onValueChange = { v ->
                                val t = v.take(UserSelfProfile.NOTE_MAX)
                                selfViewNote = t
                                userRepository.setCompanionSelfNote(companionId, t)
                            },
                            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                            placeholder = { Text("写下这个角色看到的、了解的你，如职业、称呼、境界、喜好", fontSize = 13.sp) },
                            minLines = 4,
                            supportingText = { Text("${selfViewNote.length}/${UserSelfProfile.NOTE_MAX}") }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
            }

            // 角色扮演（洪荒这类世界观）：这里只留总开关，比例 / 回复长度 / 状态卡 / 世界书在 总设置 → 角色扮演设置
            SectionTitle("角色扮演")
            SettingsCard {
                SettingsToggleRow(
                    title = "角色扮演模式",
                    subtitle = if (settings.roleplayMode) {
                        "已开启：不再使用「女友」身份和撒娇回复规则。比例、回复长度、状态卡、世界书在 总设置 → 角色扮演设置 里设置"
                    } else {
                        "开启后改用角色扮演规则 + 世界书（适合洪荒这类世界观）。详细设置在 总设置 → 角色扮演设置"
                    },
                    checked = settings.roleplayMode,
                    onCheckedChange = { v -> scope.launch { store.updateSettings(companionId) { it.copy(roleplayMode = v) } } }
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 本角色语音
            SectionTitle("语音（本角色）")
            SettingsCard {
                if (ttsProvider == com.lianyu.ai.network.tts.TtsProvider.BREEZE) {
                    BreezeVoicePicker(
                        chosen = settings.breezeVoiceId,
                        onChoose = { id -> scope.launch { store.updateSettings(companionId) { it.copy(breezeVoiceId = id) } } }
                    )
                } else {
                    CompanionVoiceSettings(
                        sid = settings.voiceSid,
                        speed = settings.voiceSpeed,
                        maxSid = maxSid,
                        provider = ttsProvider,
                        previewing = previewingVoice,
                        onSidChange = { v -> scope.launch { store.updateSettings(companionId) { it.copy(voiceSid = v) } } },
                        onSpeedChange = { v -> scope.launch { store.updateSettings(companionId) { it.copy(voiceSpeed = v) } } },
                        onPreview = { s, sp -> viewModel.previewVoice(s, sp) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Do not disturb section
            SectionTitle("免打扰")
            SettingsCard {
                SettingsToggleRow(
                    title = "免打扰",
                    checked = settings.doNotDisturbEnabled,
                    onCheckedChange = { checked ->
                        scope.launch {
                            store.updateSettings(companionId) { it.copy(doNotDisturbEnabled = checked) }
                        }
                    }
                )
                HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                SettingsToggleRow(
                    title = "夜间免打扰 (23:00-08:00)",
                    checked = settings.dndStartMinutes == 23 * 60 && settings.dndEndMinutes == 8 * 60,
                    onCheckedChange = { checked ->
                        scope.launch {
                            store.updateSettings(companionId) {
                                if (checked) it.copy(dndStartMinutes = 23 * 60, dndEndMinutes = 8 * 60)
                                else it.copy(dndStartMinutes = 0, dndEndMinutes = 0)
                            }
                        }
                    }
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Relationship section
            SectionTitle("关系与隐私")
            SettingsCard {
                if (settings.blocked) {
                    DangerRow(title = "取消拉黑", color = Color(0xFF34C759)) {
                        scope.launch {
                            store.updateSettings(companionId) { it.copy(blocked = false) }
                        }
                    }
                } else {
                    DangerRow(title = "拉黑", color = Color(0xFFFF3B30)) {
                        showBlockConfirm = true
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                DangerRow(title = "清空聊天记录", color = Color(0xFFFF3B30)) {
                    showClearConfirm = true
                }
                HorizontalDivider(modifier = Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                DangerRow(title = "重置聊天设置", color = Color(0xFFFF9500)) {
                    showResetConfirm = true
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    // Background picker dialog
    if (showBgPicker) {
        val currentKey = if (settings.useGlobalBackground) getChatBackgroundKey(context) else (settings.backgroundKey ?: "default")
        ChatBackgroundPickerDialog(
            currentKey = currentKey,
            onDismiss = { showBgPicker = false },
            onSelect = { key ->
                scope.launch {
                    store.updateSettings(companionId) { it.copy(backgroundKey = key, useGlobalBackground = false) }
                }
                showBgPicker = false
            }
        )
    }

    // Block confirm dialog
    if (showBlockConfirm) {
        AlertDialog(
            onDismissRequest = { showBlockConfirm = false },
            title = { Text("确认拉黑") },
            text = { Text("拉黑后对方将不再主动发消息。你仍可以手动发送消息。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            store.updateSettings(companionId) { it.copy(blocked = true) }
                        }
                        showBlockConfirm = false
                    }
                ) { Text("拉黑", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showBlockConfirm = false }) { Text("取消") }
            }
        )
    }

    // Clear messages confirm dialog
    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("确认清空") },
            text = { Text("清空后将无法恢复，确定要清空聊天记录吗？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            viewModel.clearChatHistory()
                        }
                        showClearConfirm = false
                    }
                ) { Text("清空", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("取消") }
            }
        )
    }

    // Reset settings confirm dialog
    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text("确认重置") },
            text = { Text("所有聊天设置将恢复默认值，包括背景、主动消息、免打扰等。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            store.resetSettings(companionId)
                            appSettingsStore.setInnerThoughtEnabled(companionId, false)
                        }
                        showResetConfirm = false
                    }
                ) { Text("重置", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) { Text("取消") }
            }
        )
    }

    
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
    )
}

@Composable
private fun SettingsCard(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
    ) {
        content()
    }
}

@Composable
private fun SettingsRow(title: String, subtitle: String? = null, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column {
            Text(text = title, fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface)
            if (subtitle != null) {
                Text(text = subtitle, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text(text = "›", fontSize = 18.sp, color = MaterialTheme.colorScheme.outline)
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface)
            if (subtitle != null) {
                Text(text = subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.primary,
                checkedTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
            )
        )
    }
}

@Composable
private fun SettingsSliderRow(
    title: String,
    subtitle: String,
    value: Float,
    onValueChange: (Float) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = title, fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface)
            Text(text = subtitle, fontSize = 14.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
        }
        Spacer(modifier = Modifier.height(4.dp))
        androidx.compose.material3.Slider(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
            valueRange = 0f..1f,
            steps = 9,
            colors = androidx.compose.material3.SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
                inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant
            )
        )
    }
}

@Composable
private fun DangerRow(title: String, color: Color, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = title, fontSize = 15.sp, color = color, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun StatusTag(text: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(text = text, fontSize = 11.sp, color = color, fontWeight = FontWeight.SemiBold)
    }
}

private fun backgroundName(key: String?, context: android.content.Context): String {
    return when (key) {
        null, "default" -> "默认白色"
        "warm_pink" -> "暖粉色"
        "lavender" -> "薰衣草"
        "ocean" -> "海洋蓝"
        "forest" -> "森林绿"
        "sunset" -> "日落橙"
        "night" -> "夜空"
        else -> if (key.startsWith("custom_")) "自定义图片" else "未知"
    }
}



/**
 * 本角色的 Breeze 音色：从语音页的音色库里挑一个，每个角色各自保存。
 * 没另选的角色跟随语音页选定的那个；点回当前默认的那个就又变回"跟随"。
 */
@Composable
private fun BreezeVoicePicker(chosen: String, onChoose: (String) -> Unit) {
    val context = LocalContext.current
    val state by CrispAsrTtsEngine.state.collectAsState()
    LaunchedEffect(Unit) { CrispAsrTtsEngine.refresh(context) }
    val defaultId = state.selectedVoiceId
    // 另选的音色被删掉后，按"跟随"显示
    val pinned = chosen.takeIf { id -> state.voices.any { it.id == id } }

    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            "挑选音色", fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        if (state.voices.isEmpty()) {
            Text(
                "还没有自定义音色，到 总设置 → 语音 → Breeze 里添加。现在用模型自带的声音。",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        } else {
            if (defaultId == null) {
                BreezeVoiceOption(
                    title = "跟随语音页",
                    subtitle = "语音页未选定音色，用模型自带的声音",
                    selected = pinned == null,
                    onClick = { onChoose("") }
                )
            }
            state.voices.forEach { voice ->
                val isDefault = voice.id == defaultId
                BreezeVoiceOption(
                    title = voice.name,
                    subtitle = if (isDefault) "默认（语音页选定）" else "${String.format("%.1f", voice.seconds)} 秒",
                    selected = if (pinned == null) isDefault else pinned == voice.id,
                    onClick = { onChoose(if (isDefault) "" else voice.id) }
                )
            }
        }
    }
}

@Composable
private fun BreezeVoiceOption(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                else MaterialTheme.colorScheme.surface
            )
            .clickable(onClick = onClick)
            .padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                title, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Text(subtitle, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** 本角色的语音设置（非 Breeze 引擎）：音色编号 / 语速，可单独设置，也可以沿用全局；带试听。 */
@Composable
private fun CompanionVoiceSettings(
    sid: Int,
    speed: Float,
    maxSid: Int,
    provider: com.lianyu.ai.network.tts.TtsProvider,
    previewing: Boolean,
    onSidChange: (Int) -> Unit,
    onSpeedChange: (Float) -> Unit,
    onPreview: (Int?, Float?) -> Unit
) {
    var draftSid by remember(sid) { mutableStateOf(sid.coerceAtLeast(0).toFloat()) }
    var draftSpeed by remember(speed) { mutableStateOf(if (speed > 0f) speed else 1.0f) }
    val supportsSid = provider == com.lianyu.ai.network.tts.TtsProvider.LOCAL

    if (supportsSid) {
        SettingsToggleRow(
            title = "单独设置音色",
            subtitle = if (sid >= 0) "本角色使用音色 #$sid" else "使用语音设置里的全局音色",
            checked = sid >= 0,
            onCheckedChange = { enabled -> onSidChange(if (enabled) draftSid.toInt().coerceIn(0, maxSid) else -1) }
        )
    } else {
        Text(
            text = "当前语音引擎没有音色编号可选，音色在语音设置里统一设置。",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)
        )
    }
    if (supportsSid && sid >= 0 && maxSid > 0) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Text(
                text = "音色 #${draftSid.toInt()} / $maxSid",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            androidx.compose.material3.Slider(
                value = draftSid,
                onValueChange = { draftSid = it },
                onValueChangeFinished = { onSidChange(draftSid.toInt().coerceIn(0, maxSid)) },
                valueRange = 0f..maxSid.toFloat(),
                modifier = Modifier.fillMaxWidth(),
                colors = androidx.compose.material3.SliderDefaults.colors(
                    thumbColor = MaterialTheme.colorScheme.primary,
                    activeTrackColor = MaterialTheme.colorScheme.primary,
                    inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant
                )
            )
        }
    }

    SettingsToggleRow(
        title = "单独设置语速",
        subtitle = if (speed > 0f) "本角色语速 ${String.format("%.1f", speed)}" else "使用语音设置里的全局语速",
        checked = speed > 0f,
        onCheckedChange = { enabled -> onSpeedChange(if (enabled) String.format("%.1f", draftSpeed).toFloat() else 0f) }
    )
    if (speed > 0f) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Text(
                text = "语速 ${String.format("%.1f", draftSpeed)}",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            androidx.compose.material3.Slider(
                value = draftSpeed,
                onValueChange = { draftSpeed = it },
                onValueChangeFinished = { onSpeedChange(String.format("%.1f", draftSpeed).toFloat()) },
                valueRange = 0.5f..2.0f,
                modifier = Modifier.fillMaxWidth(),
                colors = androidx.compose.material3.SliderDefaults.colors(
                    thumbColor = MaterialTheme.colorScheme.primary,
                    activeTrackColor = MaterialTheme.colorScheme.primary,
                    inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant
                )
            )
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "仅「本地」语音能选音色；语速本地和云端都生效",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        TextButton(
            enabled = !previewing,
            onClick = {
                onPreview(
                    if (supportsSid && sid >= 0) draftSid.toInt().coerceIn(0, maxSid) else null,
                    if (speed > 0f) draftSpeed else null
                )
            }
        ) { Text(if (previewing) "合成中…" else "试听") }
    }
}
