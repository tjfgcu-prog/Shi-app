@file:OptIn(ExperimentalMaterial3Api::class)

package com.lianyu.ai.feature.settings.ui.screen

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility

import androidx.compose.animation.core.tween

import androidx.compose.animation.fadeIn


import androidx.compose.animation.slideInVertically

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

import androidx.compose.foundation.rememberScrollState

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.collectAsState
import androidx.compose.material.icons.Icons

import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close




import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp



import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults


import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api

import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip

import androidx.compose.ui.graphics.Color


import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lianyu.ai.database.model.ApiConfig
import com.lianyu.ai.database.model.ApiProvider

import com.lianyu.ai.feature.settings.R
import com.lianyu.ai.feature.settings.ui.viewmodel.SettingsViewModel
import com.lianyu.ai.uicommon.component.SettingsTopBar
import com.lianyu.ai.uicommon.theme.PetalError
import com.lianyu.ai.uicommon.theme.PetalErrorContainer
import com.lianyu.ai.uicommon.theme.PetalGreen
import com.lianyu.ai.uicommon.theme.PetalGreenLight
import com.lianyu.ai.uicommon.theme.PetalOrange
import com.lianyu.ai.uicommon.theme.PetalPrimary
import com.lianyu.ai.uicommon.theme.ThemeMode
import com.lianyu.ai.uicommon.theme.ThemeViewModel
import com.lianyu.ai.common.AppSettingsStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.lianyu.ai.domain.LocalModelResult
import com.lianyu.ai.domain.LocalModelStatus

import androidx.compose.foundation.isSystemInDarkTheme


@Composable
fun SettingsScreen(
    onNavigateBack: () -> Unit,
    viewModel: SettingsViewModel = viewModel()
) {
    val configs by viewModel.configs.collectAsState(initial = emptyList())
    
    val fetchedModels by viewModel.fetchedModels.collectAsState()
    val modelFetchStates by viewModel.modelFetchStates.collectAsState()
    val balanceInfo by viewModel.balanceInfo.collectAsState()
    val balanceQueryFailed by viewModel.balanceQueryFailed.collectAsState()
    // [R7 FIX] connectionStatus/testedConfigs 现在是 StateFlow，需 collectAsState
    val connectionStatus by viewModel.connectionStatus.collectAsState()
    val testedConfigs by viewModel.testedConfigs.collectAsState()
    val visionEnabled by viewModel.visionEnabled.collectAsState()
    val visionModel by viewModel.visionModel.collectAsState()
    val aiModeLocal by viewModel.aiModeLocal.collectAsState()
    val contextLimit by viewModel.contextLimit.collectAsState()
    var expandedProvider by remember { mutableStateOf<ApiProvider?>(null) }
    var isVisible by remember { mutableStateOf(true) }
    var newConfigDialog by remember { mutableStateOf<ApiConfig?>(null) }
    var showProviderPicker by remember { mutableStateOf(false) }
    var showVisionModelSettings by remember { mutableStateOf(false) }
    // 视觉模型设置是盖在本页上的一层：系统返回/右划手势先关掉这一层，而不是退出整个 AI 页
    BackHandler(enabled = showVisionModelSettings) { showVisionModelSettings = false }

    var showApiTestDialog by remember { mutableStateOf(false) }
    var apiTestResult by remember { mutableStateOf<ApiTestDialogData?>(null) }
    val themeViewModel: ThemeViewModel = viewModel()
    val themeMode by themeViewModel.themeMode.collectAsState()
    val isDarkTheme = when (themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.saveResult.collect { result ->
            when (result) {
                is SettingsViewModel.SaveResult.Success -> snackbarHostState.showSnackbar(result.message)
                is SettingsViewModel.SaveResult.Error -> snackbarHostState.showSnackbar(result.message)
            }
        }
    }

    val colorScheme = MaterialTheme.colorScheme
    val backgroundColor = colorScheme.background
    val textPrimaryColor = colorScheme.onSurface
    val textSecondaryColor = colorScheme.onSurfaceVariant
    val textTertiaryColor = colorScheme.outlineVariant
    val dividerColor = colorScheme.outline
    val cardBackground = colorScheme.surfaceVariant

    LaunchedEffect(Unit) {
        viewModel.refreshConnectionStatus()
    }

    LaunchedEffect(Unit) {
        viewModel.testCompletionEvent.collect { event ->
            apiTestResult = ApiTestDialogData(
                isSuccess = event.isSuccess,
                providerName = event.providerName,
                latencyMs = event.latencyMs,
                errorMessage = event.errorMessage
            )
            showApiTestDialog = true
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = { SettingsTopBar(title = "AI", onNavigateBack = onNavigateBack) },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(backgroundColor)
                .padding(top = paddingValues.calculateTopPadding())
                .verticalScroll(rememberScrollState())
        ) {
            Spacer(modifier = Modifier.height(16.dp))

            // ====== 云端或本地 开关（左本地、右云端，默认本地）======
            Column(modifier = Modifier.padding(horizontal = 24.dp)) {
                AiModeSwitchCard(
                    isLocal = aiModeLocal,
                    onModeChange = { viewModel.setAiModeLocal(it) },
                    textPrimaryColor = textPrimaryColor,
                    textSecondaryColor = textSecondaryColor
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            if (aiModeLocal) {
                // ====== 本地页：GGUF 模型卡 + 上下文长度 ======
                GgufLocalModelSection(
                    isVisible = isVisible,
                    textPrimaryColor = textPrimaryColor,
                    textSecondaryColor = textSecondaryColor
                )
            } else {
            // ====== 云端页：API 配置 + 视觉模型设置 + 对话上下文条数 ======
            AnimatedVisibility(
                visible = isVisible,
                enter = fadeIn(tween(200)) + slideInVertically(tween(200)) { it / 4 }
            ) {
                Text(
                    text = stringResource(R.string.settings_hint),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Normal,
                    color = textTertiaryColor,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp)
                )
            }

            ApiCardsSection(
                isVisible = isVisible,
                configs = configs,
                viewModel = viewModel,
                expandedProvider = expandedProvider,
                onExpandedProviderChange = { expandedProvider = it },
                fetchedModels = fetchedModels,
                modelFetchStates = modelFetchStates,
                isDarkTheme = isDarkTheme,
                textPrimaryColor = textPrimaryColor,
                textSecondaryColor = textSecondaryColor,
                balanceInfo = balanceInfo,
                balanceQueryFailed = balanceQueryFailed,
                showProviderPicker = showProviderPicker,
                onShowProviderPickerChange = { showProviderPicker = it },
                // [R7 FIX] 传入 StateFlow 解构后的 Map 值
                connectionStatus = connectionStatus,
                testedConfigs = testedConfigs,
                visionSubtitle = if (visionEnabled) "已启用 - ${AppSettingsStore.VisionModels.getVisionModelDisplayName(visionModel)}" else "点击配置图片识别",
                onVisionClick = { showVisionModelSettings = true }
            )

            Spacer(modifier = Modifier.height(12.dp))

            Column(modifier = Modifier.padding(horizontal = 24.dp)) {
                CloudContextCards(
                    contextLimit = contextLimit,
                    onContextLimitChange = { viewModel.setContextLimit(it) },
                    textPrimaryColor = textPrimaryColor,
                    textSecondaryColor = textSecondaryColor
                )
            }
            }
            Spacer(modifier = Modifier.height(32.dp))
        }
    }

    // New API Config Dialog
    newConfigDialog?.let { newConfig ->
        val providerModels = fetchedModels[newConfig.provider.name] ?: emptyList()
        val fetchState = modelFetchStates[newConfig.provider.name] ?: SettingsViewModel.ModelFetchState()
        ApiConfigEditDialog(
            config = newConfig,
            connectionResult = SettingsViewModel.ConnectionResult(SettingsViewModel.ConnectionStatus.UNKNOWN),
            onDismiss = { newConfigDialog = null },
            onSave = { config: ApiConfig ->
                viewModel.saveConfig(config)
                newConfigDialog = null
            },
            onTest = { testConfig: ApiConfig -> viewModel.testConnection(testConfig) },
            onFetchModels = { baseUrl: String, apiKey: String, skipCertVerify: Boolean ->
                viewModel.fetchModels(baseUrl, apiKey, newConfig.provider.name, skipCertVerify)
            },
            isDarkTheme = isDarkTheme,
            textPrimaryColor = textPrimaryColor,
            textSecondaryColor = textSecondaryColor,
            availableModels = providerModels,
            modelFetchState = fetchState
        )
    }

    // Provider Picker Dialog
    if (showProviderPicker) {
        val presetProviders = listOf(
            ApiProvider.OPENAI,
            ApiProvider.DEEPSEEK,
            ApiProvider.DASHSCOPE,
            ApiProvider.KIMI,
            ApiProvider.ZHIPU,
            ApiProvider.SILICONFLOW,
            ApiProvider.OPENROUTER,
            ApiProvider.GROQ,
            ApiProvider.GEMINI,
            ApiProvider.ANTHROPIC,
            ApiProvider.XIAOMI,
            ApiProvider.IFLYTEK,
            ApiProvider.CUSTOM
        )
        val cardBackground = MaterialTheme.colorScheme.surfaceVariant
        val dividerColor = MaterialTheme.colorScheme.outline

        AlertDialog(
            onDismissRequest = { showProviderPicker = false },
            containerColor = cardBackground,
            title = {
                Text(
                    text = "选择 API 提供商",
                    color = textPrimaryColor,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    presetProviders.forEach { provider ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(dividerColor.copy(alpha = 0.3f))
                                .clickable {
                                    showProviderPicker = false
                                    newConfigDialog = ApiConfig(
                                        provider = provider,
                                        apiKey = "",
                                        baseUrl = provider.defaultBaseUrl,
                                        model = provider.defaultModel
                                    )
                                }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            ProviderLogo(
                                provider = provider,
                                size = 36.dp,
                                cornerRadius = 10.dp
                            )
                            Column {
                                Text(
                                    text = provider.displayName,
                                    color = textPrimaryColor,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = provider.defaultBaseUrl,
                                    color = textSecondaryColor,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showProviderPicker = false }) {
                    Text("取消", color = PetalPrimary)
                }
            }
        )
    }

    if (showVisionModelSettings) {
        VisionModelSettingsScreen(
            onNavigateBack = { showVisionModelSettings = false },
            viewModel = viewModel
        )
    }

    if (showApiTestDialog && apiTestResult != null) {
        ApiTestResultDialog(
            data = apiTestResult!!,
            isDarkTheme = isDarkTheme,
            onDismiss = { showApiTestDialog = false }
        )
    }
}

data class ApiTestDialogData(
    val isSuccess: Boolean,
    val providerName: String,
    val latencyMs: Long = 0L,
    val errorMessage: String? = null
)

@Composable
private fun ApiTestResultDialog(
    data: ApiTestDialogData,
    isDarkTheme: Boolean,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        icon = {
            Icon(
                imageVector = if (data.isSuccess) Icons.Filled.Check else Icons.Filled.Close,
                contentDescription = null,
                tint = if (data.isSuccess) PetalGreen else PetalError,
                modifier = Modifier.size(40.dp)
            )
        },
        title = {
            Text(
                text = if (data.isSuccess) "连接成功！" else "连接失败",
                color = if (data.isSuccess) PetalGreen else PetalError,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (data.isSuccess) "${data.providerName} API 连接测试通过" else "${data.providerName} API 无法连接，请检查配置",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 14.sp
                )

                if (data.isSuccess && data.latencyMs > 0) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(PetalGreen.copy(alpha = 0.08f))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(text = "⏱ 响应延迟: ${data.latencyMs}ms", color = PetalGreen, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text(text = when {
                            data.latencyMs < 500 -> "🚀 延迟优秀，连接速度很快"
                            data.latencyMs < 1500 -> "✅ 延迟正常，可以正常使用"
                            else -> "⚠️ 延迟较高，可能影响体验"
                        }, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                    }
                }

                if (!data.isSuccess && data.errorMessage != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(PetalErrorContainer.copy(alpha = 0.5f))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(text = data.errorMessage, color = PetalError, fontSize = 13.sp)
                    }

                    Text(
                        text = "常见问题：\n• API Key 是否正确\n• Base URL 是否完整（含 /v1）\n• 网络连接是否正常\n• 该服务商是否支持当前模型",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("知道了", color = PetalPrimary, fontWeight = FontWeight.Medium)
            }
        }
    )
}

// ==================== Extracted Sections ====================

@Composable
private fun ApiCardsSection(
    isVisible: Boolean,
    configs: List<ApiConfig>,
    viewModel: SettingsViewModel,
    expandedProvider: ApiProvider?,
    onExpandedProviderChange: (ApiProvider?) -> Unit,
    fetchedModels: Map<String, List<String>>,
    modelFetchStates: Map<String, SettingsViewModel.ModelFetchState>,
    isDarkTheme: Boolean,
    textPrimaryColor: Color,
    textSecondaryColor: Color,
    balanceInfo: com.lianyu.ai.network.AiService.BalanceInfo?,
    balanceQueryFailed: Boolean,
    showProviderPicker: Boolean,
    onShowProviderPickerChange: (Boolean) -> Unit,
    // [R7 FIX] 传入 StateFlow 解构后的 Map 值
    connectionStatus: Map<String, SettingsViewModel.ConnectionResult>,
    testedConfigs: Map<String, ApiConfig>,
    visionSubtitle: String,
    onVisionClick: () -> Unit
) {
    AnimatedVisibility(
        visible = isVisible,
        enter = fadeIn(tween(400, delayMillis = 150)) +
                slideInVertically(tween(400, delayMillis = 150)) { it / 4 }
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {

            configs.forEach { config ->
                val result = connectionStatus[viewModel.connectionKey(config)]
                    ?: SettingsViewModel.ConnectionResult(SettingsViewModel.ConnectionStatus.UNKNOWN)
                val isExpanded = expandedProvider == config.provider

                PetalSavedApiCard(
                    config = config,
                    connectionResult = result,
                    isExpanded = isExpanded,
                    isActive = config.isEnabled,
                    onExpandToggle = {
                        onExpandedProviderChange(if (isExpanded) null else config.provider)
                    },
                    onEdit = { it: ApiConfig -> viewModel.saveConfig(it) },
                    onDelete = { viewModel.deleteConfig(config) },
                    onTest = { viewModel.testConnection(config) },
                    onToggleEnabled = { viewModel.toggleConfigEnabled(config) },
                    onFetchModels = { baseUrl: String, apiKey: String, provider: String, skipCertVerify: Boolean ->
                        viewModel.fetchModels(baseUrl, apiKey, provider, skipCertVerify)
                    },
                    fetchedModels = fetchedModels,
                    modelFetchStates = modelFetchStates,
                    testedConfigs = testedConfigs,
                    connectionKey = viewModel.connectionKey(config),
                    isDarkTheme = isDarkTheme,
                    textPrimaryColor = textPrimaryColor,
                    textSecondaryColor = textSecondaryColor
                )
            }

            PetalAddApiVisionCard(
                visionSubtitle = visionSubtitle,
                onAddApiClick = { onShowProviderPickerChange(true) },
                onVisionClick = onVisionClick,
                textPrimaryColor = textPrimaryColor,
                textSecondaryColor = textSecondaryColor
            )
        }
    }
}


// ==================== GGUF 本地大模型（自定义导入）====================

@Composable
private fun GgufLocalModelSection(
    isVisible: Boolean,
    textPrimaryColor: Color,
    textSecondaryColor: Color
) {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val prefs = remember {
        context.getSharedPreferences("gguf_model_prefs", android.content.Context.MODE_PRIVATE)
    }

        val provider = remember {
        com.lianyu.ai.domain.ServiceRegistry.get(com.lianyu.ai.domain.LocalModelProvider::class.java)
    }
    var status by remember {
        mutableStateOf<LocalModelStatus>(provider?.getStatus() ?: LocalModelStatus.Unloaded)
    }
    var lastRecord by remember { mutableStateOf(provider?.getLastLoadRecord().orEmpty()) }
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    var testing by remember { mutableStateOf(false) }
    var testMessage by remember { mutableStateOf<String?>(null) }
    // 每 0.5 秒刷新一次真实状态（离开页面时自动停止）
    LaunchedEffect(Unit) {
        while (true) {
            provider?.let {
                status = it.getStatus()
                lastRecord = it.getLastLoadRecord()
            }
            nowMs = System.currentTimeMillis()
            delay(500)
        }
    }
    val ggufOn = status is LocalModelStatus.Loading ||
        status is LocalModelStatus.Loaded ||
        status is LocalModelStatus.Generating
    val busy = testing || status is LocalModelStatus.Loading || status is LocalModelStatus.Unloading
    var ggufFileName by remember { mutableStateOf(prefs.getString("gguf_file_name", null)) }
    var isCopying by remember { mutableStateOf(false) }

    val filePickerLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri: android.net.Uri? ->
        if (uri != null) {
            isCopying = true
            scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                try {
                    var pickedName: String? = null
                    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                        val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        if (cursor.moveToFirst() && nameIndex >= 0) {
                            pickedName = cursor.getString(nameIndex)
                        }
                    }

                    val targetFile = java.io.File(context.filesDir, "local_gguf_model.gguf")
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        targetFile.outputStream().use { output ->
                            input.copyTo(output, bufferSize = 1024 * 1024)
                        }
                    }
                    val localUriString = android.net.Uri.fromFile(targetFile).toString()

                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        ggufFileName = pickedName ?: "已选择文件"
                        prefs.edit()
                            .putString("gguf_file_name", ggufFileName)
                            .putString("gguf_file_uri", localUriString)
                            .commit()
                        isCopying = false
                    }
                } catch (e: Exception) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        isCopying = false
                    }
                }
            }
        }
    }

    AnimatedVisibility(
        visible = isVisible,
        enter = fadeIn(tween(400, delayMillis = 260)) +
                slideInVertically(tween(400, delayMillis = 260)) { it / 4 }
    ) {
        Column {
        // 卡片1：模型信息 + 选择文件
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(PetalPrimary.copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(text = "📦", fontSize = 22.dp.value.sp)
                    }

                    Text(
                        text = "自定义 GGUF 本地模型",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = textPrimaryColor
                    )
                }

                                Switch(
                    checked = ggufOn,
                    enabled = !busy && !isCopying && ggufFileName != null,
                    onCheckedChange = { checked ->
                        testMessage = null
                        // 先乐观更新界面，避免开关弹回；之后每 0.5 秒会用真实状态校正
                        status = if (checked) LocalModelStatus.Loading(System.currentTimeMillis())
                        else LocalModelStatus.Unloading
                        scope.launch {
                            if (checked) {
                                val result = provider?.loadModel()
                                    ?: LocalModelResult(false, "本地模型服务不可用")
                                android.widget.Toast.makeText(
                                    context,
                                    if (result.success) "模型已加载" else "加载失败：${result.message}",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                provider?.unloadModel()
                            }
                        }
                    }
                )
            }

            Text(
                text = when {
                    isCopying -> "正在复制模型文件到 App 内部..."
                    ggufFileName != null -> ggufFileName!!
                    else -> "未选择文件"
                },
                fontSize = 11.sp,
                color = textSecondaryColor,
                modifier = Modifier.fillMaxWidth()
            )

            // 状态行：只反映本进程内存里的真实情况
            val ctxPref = prefs.getInt("gguf_context_length", 8192)
            val currentStatus = status
            val (statusText, statusColor) = when (currentStatus) {
                is LocalModelStatus.Unloaded -> "○ 未加载" to textSecondaryColor
                is LocalModelStatus.Loading ->
                    "◐ 加载中… 已用 ${((nowMs - currentStatus.startedAtMs) / 1000).coerceAtLeast(0)} 秒" to Color(0xFFFFA000)
                is LocalModelStatus.Loaded ->
                    "● 已加载 · 上下文 ${currentStatus.contextLength / 1024}K · 用时 ${"%.1f".format(currentStatus.loadMs / 1000f)} 秒" to Color(0xFF4CAF50)
                is LocalModelStatus.Generating ->
                    "● 生成中 · 上下文 ${currentStatus.contextLength / 1024}K" to Color(0xFF4CAF50)
                is LocalModelStatus.Unloading ->
                    "◐ 卸载中…（正在生成时会等这一条结束）" to Color(0xFFFFA000)
                is LocalModelStatus.Failed ->
                    "✕ 加载失败：${currentStatus.reason}" to MaterialTheme.colorScheme.error
            }
            Text(
                text = statusText,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = statusColor,
                modifier = Modifier.fillMaxWidth()
            )
            if (currentStatus is LocalModelStatus.Loaded && currentStatus.contextLength != ctxPref) {
                Text(
                    text = "上下文长度已改为 ${ctxPref / 1024}K，下次生成回复时会重新加载",
                    fontSize = 11.sp,
                    color = Color(0xFFFFA000),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (lastRecord.isNotBlank()) {
                Text(
                    text = lastRecord,
                    fontSize = 11.sp,
                    color = textSecondaryColor,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Button(
                onClick = {
                    testMessage = null
                    scope.launch {
                        testing = true
                        val result = provider?.testModel() ?: LocalModelResult(false, "本地模型服务不可用")
                        testMessage = (if (result.success) "✓ " else "✕ ") + result.message
                        testing = false
                    }
                },
                enabled = !busy && !isCopying && ggufFileName != null,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (testing) "测试中…" else "加载并测试")
            }
            testMessage?.let {
                Text(text = it, fontSize = 11.sp, color = textSecondaryColor, modifier = Modifier.fillMaxWidth())
            }
            
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                                Button(
                    onClick = {
                        scope.launch {
                            // 先卸载，避免文件被删除时模型还占着内存
                            provider?.unloadModel()
                            // 删除 5GB+ 大文件放到 IO 线程，并等原生层把文件映射释放完，空间才会立刻归还
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                kotlinx.coroutines.delay(1000)
                                val modelFile = java.io.File(context.filesDir, "local_gguf_model.gguf")
                                if (modelFile.exists()) modelFile.delete()
                            }
                            prefs.edit()
                                .remove("gguf_file_name")
                                .remove("gguf_file_uri")
                                .remove("gguf_last_load_time")
                                .putBoolean("gguf_enabled", false)
                                .commit()
                            ggufFileName = null
                            android.widget.Toast.makeText(context, "模型已删除", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    },
                    enabled = !isCopying && !busy && ggufFileName != null,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("删除模型")
                                }

                Button(
                    onClick = { filePickerLauncher.launch(arrayOf("*/*")) },
                    // 已有模型时需先删除才能重新选择，避免误触覆盖当前模型
                    enabled = !isCopying && ggufFileName == null,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        when {
                            isCopying -> "复制中..."
                            ggufFileName == null -> "选择文件"
                            else -> "重新选择"
                        }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 卡片2：上下文长度设置（对应 GgufLocalModel 里的 contextLength）
        var ggufContextLength by remember {
            mutableStateOf(prefs.getInt("gguf_context_length", 8192))
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "上下文长度（Context Length）",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = textPrimaryColor
            )
            Text(
                text = "越大能记住的聊天/角色设定越长，但更吃内存、加载更慢。改完下次生成回复时生效，无需重启。",
                fontSize = 11.sp,
                color = textSecondaryColor
            )
            val contextOptions = listOf(4096, 8192, 12288, 16384, 32768)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                contextOptions.forEach { option ->
                    val selected = ggufContextLength == option
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (selected) PetalPrimary else MaterialTheme.colorScheme.surface
                            )
                            .clickable {
                                ggufContextLength = option
                                prefs.edit().putInt("gguf_context_length", option).commit()
                            }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "${option / 1024}K",
                            fontSize = 12.sp,
                            color = if (selected) Color.White else textSecondaryColor
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 卡片3：生成风格（采样参数）。关闭 = 用模型库的默认值；打开后可以自己调，下次生成回复时生效
        var samplingCustom by remember { mutableStateOf(prefs.getBoolean("gguf_sampling_custom", false)) }
        var temperature by remember { mutableFloatStateOf(prefs.getFloat("gguf_temperature", 0.7f)) }
        var topP by remember { mutableFloatStateOf(prefs.getFloat("gguf_top_p", 0.9f)) }
        var repeatPenalty by remember { mutableFloatStateOf(prefs.getFloat("gguf_repeat_penalty", 1.1f)) }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "生成风格（采样参数）",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = textPrimaryColor
                    )
                    Text(
                        text = "关闭时用模型库的默认值。打开后可以自己调：改完下次生成回复时生效，无需重启；" +
                            "第一次从关到开（或从开到关）会重新加载一次模型。",
                        fontSize = 11.sp,
                        color = textSecondaryColor
                    )
                }
                Switch(
                    checked = samplingCustom,
                    onCheckedChange = {
                        samplingCustom = it
                        prefs.edit().putBoolean("gguf_sampling_custom", it).commit()
                    }
                )
            }
            if (samplingCustom) {
                SamplingSliderRow(
                    title = "温度",
                    hint = "越高越活泼、越跳脱，越低越保守、越稳",
                    value = temperature,
                    range = 0.1f..1.5f,
                    step = 0.05f,
                    textPrimaryColor = textPrimaryColor,
                    textSecondaryColor = textSecondaryColor,
                    onValueChange = { temperature = it },
                    onValueChangeFinished = { prefs.edit().putFloat("gguf_temperature", temperature).commit() }
                )
                SamplingSliderRow(
                    title = "top_p",
                    hint = "越低越只选最稳的词，越高越敢用冷门词",
                    value = topP,
                    range = 0.5f..1.0f,
                    step = 0.05f,
                    textPrimaryColor = textPrimaryColor,
                    textSecondaryColor = textSecondaryColor,
                    onValueChange = { topP = it },
                    onValueChangeFinished = { prefs.edit().putFloat("gguf_top_p", topP).commit() }
                )
                SamplingSliderRow(
                    title = "重复惩罚",
                    hint = "大于 1 会抑制重复用词（比如抄上一轮的原话），太高会让话变别扭",
                    value = repeatPenalty,
                    range = 1.0f..1.3f,
                    step = 0.01f,
                    textPrimaryColor = textPrimaryColor,
                    textSecondaryColor = textSecondaryColor,
                    onValueChange = { repeatPenalty = it },
                    onValueChangeFinished = { prefs.edit().putFloat("gguf_repeat_penalty", repeatPenalty).commit() }
                )
                TextButton(
                    onClick = {
                        samplingCustom = false
                        temperature = 0.7f
                        topP = 0.9f
                        repeatPenalty = 1.1f
                        prefs.edit()
                            .putBoolean("gguf_sampling_custom", false)
                            .putFloat("gguf_temperature", 0.7f)
                            .putFloat("gguf_top_p", 0.9f)
                            .putFloat("gguf_repeat_penalty", 1.1f)
                            .commit()
                    }
                ) { Text("恢复默认（关闭自定义，滑条回到 0.7 / 0.9 / 1.1）", fontSize = 12.sp) }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

/** 一行滑条：标题 + 当前值 + 滑条 + 说明。拖动时只改界面上的值，松手才存。 */
@Composable
private fun SamplingSliderRow(
    title: String,
    hint: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    step: Float,
    textPrimaryColor: Color,
    textSecondaryColor: Color,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 13.sp, color = textPrimaryColor, modifier = Modifier.weight(1f))
            Text("%.2f".format(value), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = textPrimaryColor)
        }
        Slider(
            value = value,
            onValueChange = { onValueChange(kotlin.math.round(it / step) * step) },
            valueRange = range,
            steps = kotlin.math.round((range.endInclusive - range.start) / step).toInt() - 1,
            onValueChangeFinished = onValueChangeFinished
        )
        Text(hint, fontSize = 11.sp, color = textSecondaryColor)
    }
}
// ==================== Reused Components (unchanged logic) ====================

@Composable
fun ApiConfigEditDialog(
    config: ApiConfig,
    connectionResult: SettingsViewModel.ConnectionResult,
    onDismiss: () -> Unit,
    onSave: (ApiConfig) -> Unit,
    onTest: (ApiConfig) -> Unit,
    isDarkTheme: Boolean,
    textPrimaryColor: Color,
    textSecondaryColor: Color,
    onFetchModels: ((String, String, Boolean) -> Unit)? = null,
    availableModels: List<String> = emptyList(),
    modelFetchState: SettingsViewModel.ModelFetchState = SettingsViewModel.ModelFetchState()
) {
    val cardBackground = MaterialTheme.colorScheme.surfaceVariant
    val dividerColor = MaterialTheme.colorScheme.outline
    val textTertiary = MaterialTheme.colorScheme.outlineVariant

    var apiKey by remember { mutableStateOf(config.apiKey) }
    var extraApiKeys by remember { mutableStateOf(config.extraApiKeys) }
    var baseUrl by remember { mutableStateOf(config.baseUrl) }
    var model by remember { mutableStateOf(config.model) }
    var temperature by remember { mutableFloatStateOf(config.temperature) }
    var maxTokens by remember { mutableStateOf(config.maxTokens?.toString() ?: "") }
    var showModelDropdown by remember { mutableStateOf(false) }
    var skipCertVerify by remember { mutableStateOf(config.skipCertVerify) }
    var showSkipCertConfirm by remember { mutableStateOf(false) }
    var formatHint by remember { mutableStateOf(config.formatHint) }
    var lastFetchedParams by remember { mutableStateOf("") }

    val isCustom = config.provider == ApiProvider.CUSTOM
    val isValid = apiKey.isNotBlank() || baseUrl.isNotBlank()
    val hasModels = availableModels.isNotEmpty()

    val selectedModelText = when {
        modelFetchState.isLoading -> "正在获取模型列表..."
        hasModels -> model.ifEmpty { "请选择模型" }
        else -> "填写密钥后自动拉取模型"
    }

    LaunchedEffect(apiKey, baseUrl, config.provider) {
        val fetchParams = baseUrl.trim() + "|" + apiKey.trim()
        // CUSTOM：baseUrl 和 apiKey 都非空才自动拉取
        val shouldFetch = baseUrl.isNotBlank() &&
                isCustom && apiKey.isNotBlank() &&
                fetchParams != lastFetchedParams
        if (shouldFetch) {
            delay(600)
            lastFetchedParams = fetchParams
            onFetchModels?.invoke(baseUrl, apiKey.trim(), skipCertVerify)
        }
    }

    LaunchedEffect(availableModels, config.provider) {
        if (isCustom && availableModels.isNotEmpty()) {
            // CUSTOM: auto-select first only when model is blank
            if (model.isBlank()) model = availableModels.first()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = cardBackground,
        tonalElevation = 0.dp,
        title = {
            Text(
                text = "${config.provider.displayName} 配置",
                color = textPrimaryColor,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API Key（主）", color = textSecondaryColor) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = PetalPrimary,
                        unfocusedBorderColor = dividerColor,
                        focusedContainerColor = cardBackground,
                        unfocusedContainerColor = cardBackground,
                        focusedTextColor = textPrimaryColor,
                        unfocusedTextColor = textPrimaryColor
                    ),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Next
                    ),
                    singleLine = true
                )

                OutlinedTextField(
                    value = extraApiKeys,
                    onValueChange = { extraApiKeys = it },
                    label = { Text("备用 API Key（逗号分隔，轮询切换）", color = textSecondaryColor) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = PetalPrimary,
                        unfocusedBorderColor = dividerColor,
                        focusedContainerColor = cardBackground,
                        unfocusedContainerColor = cardBackground,
                        focusedTextColor = textPrimaryColor,
                        unfocusedTextColor = textPrimaryColor
                    ),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Next
                    ),
                    singleLine = true,
                    placeholder = {
                        Text("sk-xxx,sk-xxx,...", color = textTertiary, fontSize = 12.sp)
                    }
                )

                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Base URL", color = textSecondaryColor) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = PetalPrimary,
                        unfocusedBorderColor = dividerColor,
                        focusedContainerColor = cardBackground,
                        unfocusedContainerColor = cardBackground,
                        focusedTextColor = textPrimaryColor,
                        unfocusedTextColor = textPrimaryColor
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    singleLine = true
                )

                if (hasModels && onFetchModels != null) {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = selectedModelText,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Model", color = textSecondaryColor) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showModelDropdown = !showModelDropdown },
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = PetalPrimary,
                                unfocusedBorderColor = dividerColor,
                                focusedContainerColor = cardBackground,
                                unfocusedContainerColor = cardBackground,
                                focusedTextColor = textPrimaryColor,
                                unfocusedTextColor = textPrimaryColor
                            ),
                            trailingIcon = {
                                Icon(
                                    imageVector = if (showModelDropdown) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                                    contentDescription = "展开",
                                    modifier = Modifier.clickable { showModelDropdown = !showModelDropdown },
                                    tint = textSecondaryColor
                                )
                            },
                            singleLine = true
                        )
                        if (!modelFetchState.isLoading) {
                            DropdownMenu(
                                expanded = showModelDropdown,
                                onDismissRequest = { showModelDropdown = false },
                                modifier = Modifier.fillMaxWidth(0.8f)
                            ) {
                                availableModels.forEach { m ->
                                    DropdownMenuItem(
                                        text = { Text(m, color = textPrimaryColor, fontSize = 14.sp) },
                                        onClick = {
                                            model = m
                                            showModelDropdown = false
                                        }
                                    )
                                }
                            }
                        }
                    }

                    if (modelFetchState.isLoading) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = PetalPrimary
                        )
                        Text(
                            text = "正在获取模型列表...",
                            fontSize = 12.sp,
                            color = textSecondaryColor
                        )
                    }

                    modelFetchState.errorMessage?.let { error ->
                        Text(
                            text = error,
                            fontSize = 12.sp,
                            color = PetalError
                        )
                    }

                    if (hasModels && !modelFetchState.isLoading) {
                        Button(
                            onClick = {
                                // 重新获取模型列表时清空已选模型，触发自动重新选择
                                model = ""
                                lastFetchedParams = ""
                                onFetchModels?.invoke(baseUrl, apiKey.trim(), skipCertVerify)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = PetalPrimary.copy(alpha = 0.15f),
                                contentColor = PetalPrimary
                            )
                        ) {
                            Text(if (hasModels) "重新获取模型列表" else "获取模型列表", fontSize = 13.sp)
                        }
                    }
                } else {
                    OutlinedTextField(
                        value = model,
                        onValueChange = { model = it },
                        label = { Text("Model", color = textSecondaryColor) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = PetalPrimary,
                            unfocusedBorderColor = dividerColor,
                            focusedContainerColor = cardBackground,
                            unfocusedContainerColor = cardBackground,
                            focusedTextColor = textPrimaryColor,
                            unfocusedTextColor = textPrimaryColor
                        ),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        singleLine = true
                    )
                }

                Text(
                    text = "Temperature: ${String.format("%.1f", temperature)}",
                    color = textPrimaryColor,
                    fontSize = 14.sp
                )
                Slider(
                    value = temperature,
                    onValueChange = { temperature = it },
                    valueRange = 0f..2f,
                    steps = 19,
                    colors = SliderDefaults.colors(
                        thumbColor = PetalPrimary,
                        activeTrackColor = PetalPrimary
                    )
                )

                OutlinedTextField(
                    value = maxTokens,
                    onValueChange = { maxTokens = it.filter { c -> c.isDigit() } },
                    label = { Text("Max Tokens", color = textSecondaryColor) },
                    placeholder = { Text("留空则不限制回复长度", color = textSecondaryColor) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = PetalPrimary,
                        unfocusedBorderColor = dividerColor,
                        focusedContainerColor = cardBackground,
                        unfocusedContainerColor = cardBackground,
                        focusedTextColor = textPrimaryColor,
                        unfocusedTextColor = textPrimaryColor
                    ),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Done
                    ),
                    singleLine = true
                )

                // API 格式选择 — 仅对自定义 API 显示
                if (isCustom) {
                    var showFormatDropdown by remember { mutableStateOf(false) }
                    val formatOptions = mapOf(
                        "openai" to "OpenAI 兼容",
                        "anthropic" to "Anthropic 兼容"
                    )
                    val selectedFormatText = formatOptions[formatHint] ?: "OpenAI 兼容"

                    Box(modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = selectedFormatText,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("API 格式", color = textSecondaryColor) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showFormatDropdown = !showFormatDropdown },
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = PetalPrimary,
                                unfocusedBorderColor = dividerColor,
                                focusedContainerColor = cardBackground,
                                unfocusedContainerColor = cardBackground,
                                focusedTextColor = textPrimaryColor,
                                unfocusedTextColor = textPrimaryColor
                            ),
                            trailingIcon = {
                                Icon(
                                    imageVector = if (showFormatDropdown) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                                    contentDescription = "展开",
                                    modifier = Modifier.clickable { showFormatDropdown = !showFormatDropdown },
                                    tint = textSecondaryColor
                                )
                            },
                            singleLine = true
                        )
                        DropdownMenu(
                            expanded = showFormatDropdown,
                            onDismissRequest = { showFormatDropdown = false },
                            modifier = Modifier.fillMaxWidth(0.8f)
                        ) {
                            formatOptions.forEach { (key, label) ->
                                DropdownMenuItem(
                                    text = { Text(label, color = textPrimaryColor, fontSize = 14.sp) },
                                    onClick = {
                                        formatHint = key
                                        showFormatDropdown = false
                                    }
                                )
                            }
                        }
                    }
                }

                // 跳过证书验证
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "跳过证书验证",
                            color = textPrimaryColor,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "⚠️ 仅限自托管/内网服务器，开启后不再验证 SSL 证书",
                            color = PetalOrange,
                            fontSize = 11.sp
                        )
                    }
                    Switch(
                        checked = skipCertVerify,
                        onCheckedChange = { turnedOn ->
                            if (turnedOn) showSkipCertConfirm = true else skipCertVerify = false
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = PetalOrange,
                            checkedTrackColor = PetalOrange.copy(alpha = 0.3f),
                            uncheckedThumbColor = dividerColor,
                            uncheckedTrackColor = dividerColor.copy(alpha = 0.2f)
                        )
                    )
                }

        if (showSkipCertConfirm) {
                    AlertDialog(
                        onDismissRequest = { showSkipCertConfirm = false },
                        title = { Text("确认跳过证书验证？") },
                        text = {
                            Text("开启后将不再校验该服务器的 SSL 证书链和域名，任何中间人都可能截获或篡改请求内容（包括你的 API Key 和聊天内容）。仅建议连接你自己搭建、且信任网络环境的服务器时开启。")
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                skipCertVerify = true
                                showSkipCertConfirm = false
                            }) { Text("我了解风险，继续", color = PetalOrange) }
                        },
                        dismissButton = {
                            TextButton(onClick = { showSkipCertConfirm = false }) { Text("取消") }
                        }
                    )
        }
           
            }
        },
        confirmButton = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        val currentConfig = config.copy(
                            apiKey = apiKey.trim(),
                            extraApiKeys = extraApiKeys.trim(),
                            baseUrl = baseUrl.trim(),
                            model = model.trim(),
                            temperature = temperature,
                            maxTokens = maxTokens.toIntOrNull(),
                            skipCertVerify = skipCertVerify,
                            formatHint = formatHint
                        )
                        onTest(currentConfig)
                    },
                    enabled = isValid && connectionResult.status != SettingsViewModel.ConnectionStatus.TESTING,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PetalGreenLight,
                        contentColor = PetalGreen
                    )
                ) {
                    if (connectionResult.status == SettingsViewModel.ConnectionStatus.TESTING) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = PetalGreen,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text("测试")
                    }
                }

                Button(
                    onClick = {
                        onSave(
                            config.copy(
                                apiKey = apiKey.trim(),
                                extraApiKeys = extraApiKeys.trim(),
                                baseUrl = baseUrl.trim(),
                                model = model.trim(),
                                temperature = temperature,
                                maxTokens = maxTokens.toIntOrNull(),
                                skipCertVerify = skipCertVerify,
                                formatHint = formatHint
                            )
                        )
                    },
                    enabled = isValid,
                    colors = ButtonDefaults.buttonColors(containerColor = PetalPrimary)
                ) {
                    Text("保存")
                }
            }
        },
        dismissButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.Transparent,
                    contentColor = textSecondaryColor
                )
            ) {
                Text("取消")
            }
        }
    )
}
