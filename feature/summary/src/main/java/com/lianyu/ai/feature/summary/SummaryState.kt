package com.lianyu.ai.feature.summary

import android.content.Context
import com.lianyu.ai.domain.SummaryScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 一个角色（单聊）或一个群（群聊）的摘要状态。
 *
 * @param summary 当前摘要
 * @param pendingTurns 还没并入摘要的轮次（每项是一轮对话的文本），摘要成功后丢弃已并入的部分
 */
@Serializable
internal data class SummaryState(
    val summary: String = "",
    val pendingTurns: List<String> = emptyList()
)

/** 摘要状态存取：每个角色/群一个 JSON 文件，放在 filesDir/summary 下。 */
internal class SummaryStore(context: Context) {

    private val dir = File(context.filesDir, "summary").apply { mkdirs() }
    private val json = Json { ignoreUnknownKeys = true }

    private fun file(scope: SummaryScope, id: Long): File =
        File(dir, "${scope.name.lowercase()}_$id.json")

    fun load(scope: SummaryScope, id: Long): SummaryState? {
        val f = file(scope, id)
        if (!f.exists()) return null
        return runCatching { json.decodeFromString<SummaryState>(f.readText()) }.getOrNull()
    }

    /** 先写临时文件再改名：写到一半被杀进程也不会把原来的摘要文件写坏。 */
    fun save(scope: SummaryScope, id: Long, state: SummaryState) {
        runCatching {
            val target = file(scope, id)
            val text = json.encodeToString(state)
            val tmp = File(dir, target.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(target)) {
                target.writeText(text)
                tmp.delete()
            }
        }
    }

    fun delete(scope: SummaryScope, id: Long) {
        file(scope, id).delete()
    }
}
