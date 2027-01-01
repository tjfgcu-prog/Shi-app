package com.lianyu.ai.database.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.lianyu.ai.database.model.ChatMessage
import com.lianyu.ai.database.model.FileFormat
import kotlinx.coroutines.flow.Flow

@Dao
interface ChatMessageDao {

    @Query("SELECT * FROM chat_messages WHERE companionId = :companionId AND timestamp < :beforeTimestamp ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getMessagesBeforeSync(companionId: Long, beforeTimestamp: Long, limit: Int): List<ChatMessage>

    @Query("SELECT * FROM chat_messages WHERE companionId = :companionId ORDER BY timestamp DESC LIMIT :limit")
    fun getRecentMessagesForCompanion(companionId: Long, limit: Int): Flow<List<ChatMessage>>

    @Query("SELECT * FROM chat_messages WHERE companionId = :companionId ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecentMessagesSync(companionId: Long, limit: Int): List<ChatMessage>

    /** 某个时间之后的消息（时间正序），最多取最新的 [limit] 条。 */
    @Query(
        "SELECT * FROM (SELECT * FROM chat_messages WHERE companionId = :companionId AND timestamp > :after " +
            "ORDER BY timestamp DESC LIMIT :limit) ORDER BY timestamp ASC"
    )
    suspend fun getMessagesAfterSync(companionId: Long, after: Long, limit: Int): List<ChatMessage>

    @Query("SELECT * FROM chat_messages WHERE companionId = :companionId ORDER BY timestamp ASC")
    suspend fun getMessagesForCompanionSync(companionId: Long): List<ChatMessage>

    @Query("SELECT * FROM chat_messages WHERE companionId = :companionId ORDER BY timestamp DESC LIMIT 1")
    fun getLastMessageForCompanion(companionId: Long): Flow<ChatMessage?>

    @Query("SELECT * FROM chat_messages WHERE companionId = :companionId AND fileFormat = :fileFormat AND timestamp < :beforeTimestamp ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getMessagesByFileFormatBefore(companionId: Long, fileFormat: FileFormat, beforeTimestamp: Long, limit: Int): List<ChatMessage>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: ChatMessage): Long

    @Delete
    suspend fun deleteMessage(message: ChatMessage): Int

    @Query("DELETE FROM chat_messages WHERE companionId = :companionId")
    suspend fun deleteMessagesForCompanion(companionId: Long): Int

    @Query("UPDATE chat_messages SET content = :content, searchContent = :content, type = :type, linkString = :linkString WHERE id = :messageId")
    suspend fun updateMessageAsVoice(messageId: Long, content: String, type: com.lianyu.ai.database.model.MessageType, linkString: String): Int

    @Query("UPDATE chat_messages SET content = :content, searchContent = :searchContent, type = :type, linkString = :linkString WHERE id = :messageId")
    suspend fun updateMessageAsText(messageId: Long, content: String, searchContent: String, type: com.lianyu.ai.database.model.MessageType, linkString: String): Int

    @Query("UPDATE chat_messages SET content = :content, searchContent = :searchContent WHERE id = :messageId")
    suspend fun updateMessageContent(messageId: Long, content: String, searchContent: String): Int

}
