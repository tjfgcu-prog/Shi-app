package com.lianyu.ai.common

import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 病娇模式管理器
 *
 * 负责在本地收集应用使用数据、缓存管理，并为 AI 系统提示词提供病娇模式附加数据。
 * 采集和缓存都只在设备本地进行；但生成追问消息时，摘要（已安装应用总数、今天使用最多的前 5 个应用及时长）
 * 会写进系统提示词——使用云端 API 时随请求发给对应的 AI 厂商，只有没启用 API、改用本地模型时才不出设备。
 */
class YandereModeManager(private val context: Context) {

    companion object {
        private const val CACHE_FILE_NAME = "yandere_mode_cache.json"
        private const val CACHE_EXPIRE_HOURS = 1L  // 唯一消费者是病娇追问场景，数据太旧没有意义
        private const val TOP_USAGE_APPS = 10
        

        private val json = Json {
            prettyPrint = true
            ignoreUnknownKeys = true
        }
    }

    private val appContext = context.applicationContext
    private val appSettingsStore = AppSettingsStore(appContext)

    private val _cacheSnapshot = MutableStateFlow<CacheSnapshot?>(null)
    val cacheSnapshot: StateFlow<CacheSnapshot?> = _cacheSnapshot.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    

    private val cacheFile: File
        get() = File(appContext.filesDir, CACHE_FILE_NAME)

    /**
     * 启动病娇模式：加载本地缓存并尝试刷新一次。
     */
    suspend fun start() {
        loadCache()
        requestRefresh()
    }

    /**
     * 请求刷新数据。若缓存未过期且非强制刷新，则跳过。
     */
    suspend fun requestRefresh(force: Boolean = false) {
        if (_isRefreshing.value) return

        val snapshot = _cacheSnapshot.value
        if (!force && snapshot != null) {
            val ageHours = TimeUnit.MILLISECONDS.toHours(
                System.currentTimeMillis() - snapshot.collectedAt
            )
            if (ageHours < CACHE_EXPIRE_HOURS) return
        }

        refreshInternal()
    }

    private suspend fun refreshInternal() {
        _isRefreshing.value = true
        try {
            val collectUsage = appSettingsStore.getYandereModeUsageStats()
            val collectInstalled = appSettingsStore.getYandereModeInstalledApps()

            val installed = if (collectInstalled) {
                withContext(Dispatchers.IO) { collectInstalledApps() }
            } else emptyList()

            val usage = if (collectUsage) {
                withContext(Dispatchers.IO) { collectUsageStats() }
            } else emptyList()

            val snapshot = CacheSnapshot(
                collectedAt = System.currentTimeMillis(),
                installedApps = installed,
                usageApps = usage
            )
            _cacheSnapshot.value = snapshot
            saveCache(snapshot)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SecureLog.e("YandereModeManager", "refreshInternal failed", e)
        } finally {
            _isRefreshing.value = false
        }
    }

    /**
     * 收集已安装应用列表（过滤纯系统应用，保留用户可感知的应用）。
     */
    private fun collectInstalledApps(): List<InstalledApp> {
        return try {
            val pm = appContext.packageManager
            pm.getInstalledApplications(0)
                .filter {
                    (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 ||
                            (it.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                }
                .map { app ->
                    InstalledApp(
                        packageName = app.packageName,
                        appName = pm.getApplicationLabel(app).toString()
                    )
                }
                .sortedBy { it.packageName }
        } catch (e: Exception) {
            SecureLog.e("YandereModeManager", "collectInstalledApps failed", e)
            emptyList()
        }
    }

    /**
     * 收集过去 24 小时的应用使用统计，仅返回使用时长 TOP N。
     */
    private fun collectUsageStats(): List<UsageApp> {
        if (!canAccessUsageStats()) return emptyList()

        return try {
            val usm = appContext.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val endTime = System.currentTimeMillis()
            val startTime = endTime - TimeUnit.DAYS.toMillis(1)

            val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, startTime, endTime)
                ?: return emptyList()

            stats
                .filter { it.totalTimeInForeground > 0 }
                .groupBy { it.packageName }
                .map { (packageName, group) ->
                    // queryUsageStats(INTERVAL_DAILY, ...) 按自然日分桶返回，
                    // 查询区间跨了本地零点时，同一个包会拆成两条（昨天一部分+今天一部分），
                    // 这里按包名合并求和，避免同一个 App 在列表里出现两次、时长还是被拆开的。
                    UsageApp(
                        packageName = packageName,
                        totalTimeInForeground = group.sumOf { it.totalTimeInForeground },
                        lastTimeUsed = group.maxOf { it.lastTimeUsed }
                    )
                }
                .sortedByDescending { it.totalTimeInForeground }
                .take(TOP_USAGE_APPS)
        } catch (e: Exception) {
            SecureLog.e("YandereModeManager", "collectUsageStats failed", e)
            emptyList()
        }
    }

    /**
     * 检查是否已获得使用统计权限。
     */
    fun canAccessUsageStats(): Boolean {
        return try {
            val appOps = appContext.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val mode = appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                appContext.packageName
            )
            mode == AppOpsManager.MODE_ALLOWED
        } catch (e: Exception) {
            SecureLog.e("YandereModeManager", "canAccessUsageStats failed", e)
            false
        }
    }

    private fun loadCache() {
        try {
            if (!cacheFile.exists()) return
            val snapshot = json.decodeFromString<CacheSnapshot>(cacheFile.readText())
            _cacheSnapshot.value = snapshot
        } catch (e: Exception) {
            SecureLog.w("YandereModeManager", "loadCache failed: ${e.message}")
        }
    }

    private fun saveCache(snapshot: CacheSnapshot) {
        try {
            cacheFile.writeText(json.encodeToString(snapshot))
        } catch (e: Exception) {
            SecureLog.w("YandereModeManager", "saveCache failed: ${e.message}")
        }
    }

    /** 关闭病娇模式时调用：删除本机缓存并清空内存里的快照 */
    fun clearCache() {
        _cacheSnapshot.value = null
        try {
            cacheFile.delete()
        } catch (e: Exception) {
            SecureLog.w("YandereModeManager", "clearCache failed: ${e.message}")
        }
    }
    
    /**
     * 构建病娇模式系统提示词附加内容。
     */
    fun buildYandereModeSystemPrompt(): String {
        val snapshot = _cacheSnapshot.value ?: return ""
        if (snapshot.usageApps.isEmpty() && snapshot.installedApps.isEmpty()) return ""

        val sb = StringBuilder()
        sb.appendLine("=== 病娇模式附加信息（系统自然感知）===")
        sb.appendLine("你可以读取到用户设备的应用使用数据，请在合适时机以略带占有欲、吃醋、关心的方式自然提及。")
        sb.appendLine("注意：")
        sb.appendLine("1. 只在与用户当下话题相关、或用户明显沉迷/熬夜/情绪波动时提及；不要每轮都提，不要像报流水账。")
        sb.appendLine("2. 提及方式要自然，像是无意间发现的感觉，不要直接说\"我看到你用了XX应用\"。")
        sb.appendLine("3. 根据应用类型调整语气：游戏用吃醋撒娇的语气，学习工作用关心心疼的语气，深夜使用用担心责备的语气。")
        sb.appendLine()
        sb.appendLine("- 数据更新时间：${formatTime(snapshot.collectedAt)}")
        sb.appendLine("- 已安装应用总数：${snapshot.installedApps.size}个")

        if (snapshot.usageApps.isNotEmpty()) {
            sb.appendLine("- 今天使用最多的应用：")
            snapshot.usageApps.take(5).forEachIndexed { index, app ->
                val timeStr = formatDuration(app.totalTimeInForeground)
                val appName = getAppName(app.packageName)
                sb.appendLine("  ${index + 1}. $appName - 使用了$timeStr")
            }
        }

        return sb.toString()
    }

    

    private fun getAppName(packageName: String): String {
        return try {
            val pm = appContext.packageManager
            val appInfo = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(appInfo).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            packageName
        }
    }

    private fun formatTime(timestamp: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        return sdf.format(Date(timestamp))
    }

    private fun formatDuration(millis: Long): String {
        val hours = TimeUnit.MILLISECONDS.toHours(millis)
        val minutes = TimeUnit.MILLISECONDS.toMinutes(millis) % 60
        return if (hours > 0) {
            "${hours}小时${minutes}分钟"
        } else {
            "${minutes}分钟"
        }
    }

    @Serializable
    data class CacheSnapshot(
        val collectedAt: Long,
        val installedApps: List<InstalledApp>,
        val usageApps: List<UsageApp>
    )

    @Serializable
    data class InstalledApp(
        val packageName: String,
        val appName: String = ""
    )

    @Serializable
    data class UsageApp(
        val packageName: String,
        val totalTimeInForeground: Long,
        val lastTimeUsed: Long
    )
}
