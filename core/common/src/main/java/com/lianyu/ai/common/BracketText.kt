package com.lianyu.ai.common

/**
 * 去掉文字里括号包着的内容（心理活动、动作描写，如"（偷偷凑近你）"）。
 *
 * 「心理活动描写」开关关闭时，提示词里只是"请求"模型别写括号，小模型有时不听；
 * 这里是硬保证：存库前把括号连同里面的话一起去掉。
 */
object BracketText {

    private val OPENERS = charArrayOf('（', '(')
    private val CLOSERS = charArrayOf('）', ')')

    /**
     * 去掉中文圆括号（）和英文圆括号()里的内容（含括号本身），支持嵌套；
     * 只有开括号没有闭括号（输出被截断）时，从那个开括号起到结尾一起去掉。
     * 整段文字都在括号里（去完是空的）时原样返回，免得发出空气泡。
     */
    fun strip(text: String): String {
        if (text.none { it in OPENERS }) return text

        val out = StringBuilder()
        var depth = 0
        for (ch in text) {
            when {
                ch in OPENERS -> depth++
                ch in CLOSERS -> if (depth > 0) depth-- else out.append(ch)
                depth == 0 -> out.append(ch)
            }
        }
        // 去掉括号后每行两头可能留下空格，空出来的行也不要
        val cleaned = out.toString()
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
        return cleaned.ifBlank { text }
    }
}
