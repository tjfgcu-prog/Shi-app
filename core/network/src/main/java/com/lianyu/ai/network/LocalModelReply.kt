package com.lianyu.ai.network

/**
 * 本地模型输出的统一清洗：单聊、群聊、主动消息、追问共用。
 *
 * 去掉包裹引号、模仿历史格式带出的"名字："前缀，
 * 丢弃空行以及模型替用户续写的"用户："行。
 */
object LocalModelReply {

    private val QUOTES = charArrayOf('"', '“', '”')

    fun clean(raw: String, name: String): String {
        return raw.lines()
            .map { line ->
                val s = line.trim()
                val wrapped = s.length >= 2 && s.first() in QUOTES && s.last() in QUOTES
                val unquoted = if (wrapped || s.count { it in QUOTES } == 1) s.trim(*QUOTES).trim() else s
                unquoted.removePrefix("$name：").removePrefix("$name:").trim()
            }
            .filter { it.isNotEmpty() && !it.startsWith("用户：") }
            .joinToString("\n")
    }
}
