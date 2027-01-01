package com.lianyu.ai.network.tts

/**
 * 把一段文字按字数上限切成几段（用于语音合成）。
 * 优先在句号、感叹号、问号、换行、逗号处切，找不到合适的位置就硬切。
 */
object TtsTextSplitter {

    private val CUT_CHARS = charArrayOf('。', '！', '？', '\n', '，')

    fun split(text: String, maxChars: Int): List<String> {
        require(maxChars > 0) { "maxChars must be positive" }
        if (text.length <= maxChars) return listOf(text)
        val chunks = mutableListOf<String>()
        var remaining = text
        while (remaining.length > maxChars) {
            // 优先在句号/感叹号/问号/换行/逗号处切（要落在后半段，免得切出太短的碎片），找不到就硬切
            val window = remaining.substring(0, maxChars)
            val cutIdx = window.lastIndexOfAny(CUT_CHARS)
            val cut = if (cutIdx > maxChars / 2) cutIdx + 1 else maxChars
            chunks.add(remaining.substring(0, cut))
            remaining = remaining.substring(cut)
        }
        if (remaining.isNotBlank()) chunks.add(remaining)
        return chunks
    }
}
