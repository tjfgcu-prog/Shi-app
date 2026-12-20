package com.lianyu.ai.network.tts

/**
 * 把一段文字按字数上限切成几段（用于语音合成）。
 * 优先在句号、感叹号、问号、换行、逗号处切，找不到合适的位置就硬切。
 */
object TtsTextSplitter {

    /**
     * Breeze 单段最多多少字。
     * 这台手机上 Breeze 每个字约 2~8 秒，再加每次约 17 秒的固定开销，
     * 段越长越容易超时；聊天里单个语音气泡和合成时的单段都用这个上限。
     */
    const val BREEZE_MAX_CHARS = 35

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
