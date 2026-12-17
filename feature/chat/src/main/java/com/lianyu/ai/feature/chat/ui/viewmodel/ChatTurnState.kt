package com.lianyu.ai.feature.chat.ui.viewmodel

import com.lianyu.ai.common.StickerInfo
import kotlinx.coroutines.sync.Mutex

/**
 * Encapsulates per-turn mutable state for a chat conversation.
 *
 * Extracted from ChatViewModel to give explicit lifecycle to previously
 * scattered mutable fields: sticker state and concurrency mutex.
 */
class ChatTurnState {
    /** Whether a sticker was already sent during this turn. */
    var stickerSentThisTurn: Boolean = false

    /** Sticker queued by TextProcessor but not yet persisted. Used to randomize sticker/text order. */
    var pendingSticker: StickerInfo? = null

    /** Mutex for atomic sticker send operations. */
    val stickerMutex: Mutex = Mutex()

    /** Reset turn state for a new message. */
    fun reset() {
        stickerSentThisTurn = false
        pendingSticker = null
        
    }



    

}
