package com.lianyu.ai.feature.chat.ui.viewmodel

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatReplyRegistryTest {

    // 注册表是进程级单例：每个用例用自己的角色 id，互不影响
    @Test
    fun busyFollowsBeginAndEnd() {
        val id = 900_001L
        runBlocking {
            assertFalse(ChatReplyRegistry.isBusy(id).first())
            ChatReplyRegistry.begin(id)
            assertTrue(ChatReplyRegistry.isBusy(id).first())
            ChatReplyRegistry.begin(id)
            ChatReplyRegistry.end(id)
            assertTrue(ChatReplyRegistry.isBusy(id).first())
            ChatReplyRegistry.end(id)
            assertFalse(ChatReplyRegistry.isBusy(id).first())
        }
    }

    @Test
    fun extraEndDoesNotBreakTheNextBegin() {
        val id = 900_002L
        runBlocking {
            ChatReplyRegistry.end(id)
            ChatReplyRegistry.begin(id)
            assertTrue(ChatReplyRegistry.isBusy(id).first())
            ChatReplyRegistry.end(id)
            assertFalse(ChatReplyRegistry.isBusy(id).first())
        }
    }

    @Test
    fun busyIsPerCompanion() {
        val a = 900_003L
        val b = 900_004L
        runBlocking {
            ChatReplyRegistry.begin(a)
            assertTrue(ChatReplyRegistry.isBusy(a).first())
            assertFalse(ChatReplyRegistry.isBusy(b).first())
            ChatReplyRegistry.end(a)
        }
    }

    @Test
    fun lockIsSharedPerCompanion() {
        assertSame(ChatReplyRegistry.lockOf(900_005L), ChatReplyRegistry.lockOf(900_005L))
        assertNotSame(ChatReplyRegistry.lockOf(900_005L), ChatReplyRegistry.lockOf(900_006L))
    }

    @Test
    fun pendingErrorIsTakenOnlyOnce() {
        val id = 900_007L
        runBlocking {
            assertNull(ChatReplyRegistry.pendingError(id).first())
            ChatReplyRegistry.postError(id, "回复被打断，请重试")
            assertEquals("回复被打断，请重试", ChatReplyRegistry.pendingError(id).first())
            assertEquals("回复被打断，请重试", ChatReplyRegistry.takeError(id))
            assertNull(ChatReplyRegistry.takeError(id))
            assertNull(ChatReplyRegistry.pendingError(id).first())
        }
    }
}
