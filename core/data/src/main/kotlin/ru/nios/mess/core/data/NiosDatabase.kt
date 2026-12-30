package ru.nios.mess.core.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "chats")
data class ChatEntity(
    @PrimaryKey val id: Long,
    val isSaved: Boolean,
    val chatType: String,
    val name: String,
    val username: String?,
    val avatarUrl: String?,
    val lastMessagePreview: String,
    val lastMessageTime: String?,
    val lastMessageTimestamp: Long,
    val unreadCount: Int,
    val membersCount: Int,
    val isSecret: Boolean,
    val isPinned: Boolean,
    val pinnedAt: String?,
    val isArchived: Boolean,
    val notificationsMuted: Boolean,
    val isOnline: Boolean,
    val partnerUserId: Long?,
)

@Entity(tableName = "messages", indices = [androidx.room.Index(value = ["chatId", "isDeleted", "id"])])
data class MessageEntity(
    @PrimaryKey val id: Long,
    val chatId: Long,
    val senderId: Long,
    val senderDisplayName: String,
    val msgType: String,
    val text: String,
    val isE2ee: Boolean,
    val e2eeDecrypted: Boolean,
    val replyToId: Long?,
    val mediaUrl: String?,
    val reactionsJson: String,
    val isDeleted: Boolean,
    val sentAt: String?,
    val editedAt: String?,
)

@Entity(tableName = "peer_identities")
data class PeerIdentityEntity(
    @PrimaryKey val userId: Long,
    val epoch: String,
    val dhPublicB64: String,
    val edPublicB64: String,
    val updatedAt: Long,
)

@Dao
interface ChatDao {
    @Query("SELECT * FROM chats ORDER BY isPinned DESC, pinnedAt DESC, lastMessageTimestamp DESC")
    fun observeAll(): Flow<List<ChatEntity>>

    @Query("SELECT * FROM chats WHERE id = :chatId LIMIT 1")
    fun observeById(chatId: Long): Flow<ChatEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(chats: List<ChatEntity>)

    @Query("UPDATE chats SET unreadCount = 0 WHERE id = :chatId")
    suspend fun clearUnread(chatId: Long)

    @Query("UPDATE chats SET isPinned = :pinned WHERE id = :chatId")
    suspend fun setPinned(chatId: Long, pinned: Boolean)

    @Query("UPDATE chats SET isArchived = :archived WHERE id = :chatId")
    suspend fun setArchived(chatId: Long, archived: Boolean)

    @Query("UPDATE chats SET isOnline = :online WHERE partnerUserId = :userId")
    suspend fun setPartnerOnline(userId: Long, online: Boolean)

    @Query("DELETE FROM chats")
    suspend fun clearAll()
}

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE chatId = :chatId AND isDeleted = 0 ORDER BY id DESC")
    fun observeByChat(chatId: Long): Flow<List<MessageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(messages: List<MessageEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(message: MessageEntity)

    @Query("SELECT id FROM messages WHERE chatId = :chatId AND isDeleted = 0 AND isE2ee = 1 AND e2eeDecrypted = 0 AND id < :before ORDER BY id DESC")
    suspend fun lockedBefore(chatId: Long, before: Long): List<Long>

    @Query("UPDATE messages SET isDeleted = 1 WHERE id = :messageId")
    suspend fun markDeleted(messageId: Long)

    @Query("SELECT reactionsJson FROM messages WHERE chatId = :chatId AND id = :messageId AND isDeleted = 0")
    suspend fun reactions(chatId: Long, messageId: Long): String?

    @Query("UPDATE messages SET reactionsJson = :reactionsJson WHERE id = :messageId")
    suspend fun updateReactions(messageId: Long, reactionsJson: String)

    @Query("DELETE FROM messages")
    suspend fun clearAll()
}

@Dao
interface PeerIdentityDao {
    @Query("SELECT * FROM peer_identities WHERE userId = :userId LIMIT 1")
    suspend fun get(userId: Long): PeerIdentityEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(identity: PeerIdentityEntity)

    @Query("DELETE FROM peer_identities")
    suspend fun clearAll()
}

@Database(
    entities = [ChatEntity::class, MessageEntity::class, PeerIdentityEntity::class],
    version = 2,
    exportSchema = false,
)
abstract class NiosDatabase : RoomDatabase() {
    companion object {
        val indexMessages = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS index_messages_chatId_isDeleted_id ON messages(chatId, isDeleted, id)")
            }
        }
    }

    abstract fun chatDao(): ChatDao
    abstract fun messageDao(): MessageDao
    abstract fun peerIdentityDao(): PeerIdentityDao
}
