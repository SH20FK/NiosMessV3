package ru.nios.mess.core.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

@Entity(tableName = "chats", indices = [Index(value = ["previewExpiresAtMs"])])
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
    @androidx.room.ColumnInfo(defaultValue = "0") val markedUnread: Boolean = false,
    val previewExpiresAtMs: Long? = null,
)

@Entity(
    tableName = "messages",
    indices = [Index(value = ["chatId", "isDeleted", "id"]), Index(value = ["expiresAtMs"])],
)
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
    val attachment: String? = null,
    val expiresAtMs: Long? = null,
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
abstract class ChatDao(private val database: NiosDatabase) {
    private val cipher get() = database.historyCipher

    @Query("SELECT MIN(previewExpiresAtMs) FROM chats")
    abstract fun nextPreviewExpiry(): Flow<Long?>

    @Query("SELECT id FROM chats WHERE previewExpiresAtMs <= :now")
    protected abstract suspend fun expiredPreviewIds(now: Long): List<Long>

    @Query("UPDATE chats SET lastMessagePreview = :empty, previewExpiresAtMs = NULL WHERE id = :id AND previewExpiresAtMs <= :now")
    protected abstract suspend fun clearPreview(id: Long, now: Long, empty: String)

    internal suspend fun expirePreviews(now: Long) {
        for (id in expiredPreviewIds(now)) clearPreview(id, now, cipher.sealPreview(id, ""))
    }

    private fun readChat(chat: ChatEntity): ChatEntity =
        if (chat.previewExpiresAtMs.isDue()) chat.withoutPreview() else cipher.readChat(chat)

    @Query("SELECT id FROM chats WHERE notificationsMuted = 1")
    abstract fun observeMutedIds(): Flow<List<Long>>

    @Query("SELECT * FROM chats ORDER BY isPinned DESC, pinnedAt DESC, lastMessageTimestamp DESC")
    protected abstract fun storedChats(): Flow<List<ChatEntity>>

    fun observeAll(): Flow<List<ChatEntity>> =
        storedChats().map { it.map(::readChat) }.flowOn(Dispatchers.IO)

    @Query("SELECT * FROM chats WHERE id = :chatId LIMIT 1")
    protected abstract fun storedChat(chatId: Long): Flow<ChatEntity?>

    fun observeById(chatId: Long): Flow<ChatEntity?> =
        storedChat(chatId).map { it?.let(::readChat) }.flowOn(Dispatchers.IO)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertChats(chats: List<ChatEntity>)

    suspend fun upsertAll(chats: List<ChatEntity>) {
        insertChats(withContext(Dispatchers.IO) {
            chats.map { cipher.storeChat(if (it.previewExpiresAtMs.isDue()) it.withoutPreview() else it) }
        })
    }

    @Query("UPDATE chats SET unreadCount = 0, markedUnread = 0 WHERE id = :chatId")
    abstract suspend fun clearUnread(chatId: Long)

    @Query("UPDATE chats SET isPinned = :pinned WHERE id = :chatId")
    abstract suspend fun setPinned(chatId: Long, pinned: Boolean)

    @Query("UPDATE chats SET isArchived = :archived WHERE id = :chatId")
    abstract suspend fun setArchived(chatId: Long, archived: Boolean)

    @Query("UPDATE chats SET isOnline = :online WHERE partnerUserId = :userId")
    abstract suspend fun setPartnerOnline(userId: Long, online: Boolean)

    @Query("SELECT id FROM chats WHERE isSaved = 0 AND isSecret = 0 AND chatType IN ('group', 'channel')")
    abstract suspend fun communities(): List<Long>

    @Query("DELETE FROM chats WHERE id = :chatId AND isSecret = 0 AND isSaved = 0")
    abstract suspend fun remove(chatId: Long)

    @Query("DELETE FROM chats")
    abstract suspend fun clearAll()
}

@Entity(tableName = "history_boundary")
data class HistoryBoundary(
    @PrimaryKey val chatId: Long,
    val throughId: Long,
    val resumeBefore: Long? = null,
    val pendingHead: Long? = null,
)

@Dao
abstract class MessageDao(private val database: NiosDatabase) {
    private val cipher get() = database.historyCipher

    @Query("SELECT MIN(expiresAtMs) FROM messages")
    abstract fun nextMessageExpiry(): Flow<Long?>

    @Query("""
        UPDATE messages SET isDeleted = 1, text = '', attachment = NULL, mediaUrl = NULL,
            reactionsJson = '{}', expiresAtMs = NULL
        WHERE expiresAtMs <= :now
    """)
    abstract suspend fun expireMessages(now: Long)

    @Query("SELECT * FROM history_boundary WHERE chatId = :chatId")
    abstract suspend fun boundary(chatId: Long): HistoryBoundary?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun saveBoundary(value: HistoryBoundary)

    @Query("DELETE FROM history_boundary WHERE chatId = :chatId")
    abstract suspend fun resetBoundary(chatId: Long)

    @Query("DELETE FROM messages WHERE chatId = :chatId")
    abstract suspend fun removeChat(chatId: Long)

    @Query("DELETE FROM history_boundary")
    abstract suspend fun clearBoundaries()

    @Query("SELECT MIN(id) FROM messages WHERE chatId = :chatId")
    abstract suspend fun firstCachedId(chatId: Long): Long?

    @Query("SELECT * FROM messages WHERE chatId = :chatId AND id BETWEEN :low AND :high")
    protected abstract suspend fun storedRange(chatId: Long, low: Long, high: Long): List<MessageEntity>

    suspend fun range(chatId: Long, low: Long, high: Long): List<MessageEntity> {
        val rows = storedRange(chatId, low, high)
        return withContext(Dispatchers.IO) { rows.map { cipher.readMessage(it.expireIfDue()) } }
    }

    @Query("SELECT * FROM messages WHERE chatId = :chatId AND isDeleted = 0 ORDER BY id DESC")
    protected abstract fun storedMessages(chatId: Long): Flow<List<MessageEntity>>

    // Room invalidates the entire query on a single reaction. Reuse unchanged rows
    // only in the lifetime of this chat collector, never across users or chats.
    fun observeByChat(chatId: Long): Flow<List<MessageEntity>> = kotlinx.coroutines.flow.flow {
        var previous = emptyMap<Long, Pair<MessageEntity, MessageEntity>>()
        storedMessages(chatId).collect { rows ->
            val next = HashMap<Long, Pair<MessageEntity, MessageEntity>>(rows.size)
            val decoded = rows.mapNotNull { encrypted ->
                if (encrypted.expiresAtMs.isDue()) return@mapNotNull null
                val pair = previous[encrypted.id]?.takeIf { it.first == encrypted }
                    ?: (encrypted to cipher.readMessage(encrypted))
                next[encrypted.id] = pair
                pair.second
            }
            previous = next
            emit(decoded)
        }
    }.flowOn(Dispatchers.IO)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertMessages(messages: List<MessageEntity>)

    suspend fun upsertAll(messages: List<MessageEntity>) {
        insertMessages(withContext(Dispatchers.IO) { messages.map { cipher.storeMessage(it.expireIfDue()) } })
    }

    suspend fun upsert(message: MessageEntity) = upsertAll(listOf(message))

    @Query("""
        SELECT id FROM messages WHERE chatId = :chatId AND isDeleted = 0 AND isE2ee = 1
            AND e2eeDecrypted = 0 AND id < :before AND (expiresAtMs IS NULL OR expiresAtMs > :now)
        ORDER BY id DESC
    """)
    protected abstract suspend fun lockedAt(chatId: Long, before: Long, now: Long): List<Long>

    suspend fun lockedBefore(chatId: Long, before: Long): List<Long> =
        lockedAt(chatId, before, System.currentTimeMillis())

    @Query("UPDATE messages SET isDeleted = 1, text = '', attachment = NULL, mediaUrl = NULL, reactionsJson = '{}', expiresAtMs = NULL WHERE id = :messageId")
    abstract suspend fun markDeleted(messageId: Long)

    @Query("SELECT reactionsJson FROM messages WHERE chatId = :chatId AND id = :messageId AND isDeleted = 0")
    abstract suspend fun reactions(chatId: Long, messageId: Long): String?

    @Query("UPDATE messages SET reactionsJson = :reactionsJson WHERE id = :messageId AND isDeleted = 0")
    abstract suspend fun updateReactions(messageId: Long, reactionsJson: String)

    @Query("DELETE FROM messages")
    abstract suspend fun clearAll()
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
    entities = [ChatEntity::class, MessageEntity::class, PeerIdentityEntity::class, HistoryBoundary::class],
    version = 6,
    exportSchema = false,
)
abstract class NiosDatabase : RoomDatabase() {
    private lateinit var storage: HistoryStorage

    internal val historyCipher by lazy {
        if (openHelper.databaseName == null) {
            HistoryCipher.random()
        } else {
            // A write may be the very first operation. Run onOpen before preparing its values.
            openHelper.writableDatabase
            storage.cipher
        }
    }

    companion object {
        fun open(context: Context): NiosDatabase = open(context, "niosmess_v3.db", HistoryStorage())

        internal fun open(context: Context, name: String, storage: HistoryStorage): NiosDatabase =
            Room.databaseBuilder(context, NiosDatabase::class.java, name)
                .addMigrations(indexMessages, historySync, storage.encryptHistory, unreadMarker, expiry)
                .addCallback(storage)
                .build()
                .also { it.storage = storage }

        val expiry = object : androidx.room.migration.Migration(5, 6) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN expiresAtMs INTEGER")
                db.execSQL("ALTER TABLE chats ADD COLUMN previewExpiresAtMs INTEGER")
                db.execSQL("CREATE INDEX index_messages_expiresAtMs ON messages(expiresAtMs)")
                db.execSQL("CREATE INDEX index_chats_previewExpiresAtMs ON chats(previewExpiresAtMs)")
            }
        }

        val unreadMarker = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chats ADD COLUMN markedUnread INTEGER NOT NULL DEFAULT 0")
            }
        }

        val historySync = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN attachment TEXT")
                db.execSQL("CREATE TABLE history_boundary (chatId INTEGER NOT NULL PRIMARY KEY, throughId INTEGER NOT NULL, resumeBefore INTEGER, pendingHead INTEGER)")
                db.execSQL("UPDATE messages SET text = '', mediaUrl = NULL WHERE isDeleted = 1")
            }
        }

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
