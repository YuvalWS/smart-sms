package app.smsmanager.data

import android.content.Context
import androidx.room.ColumnInfo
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
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/** `json` holds the engine's `Rule`; the other columns are copies used for queries. */
@Entity(tableName = "rule")
data class RuleRow(@PrimaryKey val id: String, val list: String, val priority: Int, val json: String)

@Entity(tableName = "forward_target")
data class TargetRow(@PrimaryKey val id: String, val name: String, val json: String)

enum class LogStatus { QUEUED, SENDING, SENT, FAILED, DENIED, RATE_LIMITED, LOOP, SKIPPED }

@Entity(tableName = "forward_log", indices = [Index("targetId", "createdAt"), Index("bodyHash", "createdAt")])
data class ForwardLog(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val createdAt: Long,
    val updatedAt: Long,
    val sender: String,
    val ruleName: String,
    val targetId: String?,
    val targetName: String,
    val status: LogStatus,
    val attempt: Int = 0,
    val httpCode: Int? = null,
    val error: String? = null,
    /** The rendered webhook body or SMS text. Never stored for denied messages. */
    val payload: String? = null,
    val bodyHash: String? = null,
)

/**
 * The activity log: one row per incoming SMS, with what the spam layers decided and what forwarding did. [mode] says
 * whether the verdict was applied (DEFAULT) or only recorded while another app is the default (SHADOW).
 */
@Entity(tableName = "shadow_log", indices = [Index("createdAt")])
data class ShadowLog(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val createdAt: Long,
    val sender: String,
    val body: String,
    val simSlot: Int?,
    val action: String,
    val layer: Int,
    val ruleId: String?,
    val reason: String,
    @ColumnInfo(defaultValue = "'SHADOW'") val mode: String = "SHADOW",
    /** e.g. "1 forward(s)" or "Not forwarded: looks like a sign-in code"; empty when no forwarding rule matched. */
    @ColumnInfo(defaultValue = "''") val forwardNote: String = "",
)

@Entity(tableName = "message_verdict", primaryKeys = ["providerId", "isMms"])
data class MessageVerdict(
    val providerId: Long,
    val isMms: Boolean,
    val threadId: Long,
    val action: String,
    val layer: Int,
    val ruleId: String?,
    val reason: String,
    val aiConfidence: Double?,
    val userOverride: String,
    val createdAt: Long,
)

/**
 * One row per conversation SMS Manager has an opinion about. [hidden] = in the Spam folder, out of the inbox.
 * [sender], [reason] and [snippet] describe the message that hid it, for the Spam folder list.
 */
@Entity(tableName = "thread_state")
data class ThreadState(
    @PrimaryKey val threadId: Long,
    val hidden: Boolean,
    val updatedAt: Long,
    @ColumnInfo(defaultValue = "''") val sender: String = "",
    @ColumnInfo(defaultValue = "''") val reason: String = "",
    @ColumnInfo(defaultValue = "''") val snippet: String = "",
    /** Set when the user takes the thread out of the Spam folder; "Check past messages" then leaves it alone. */
    @ColumnInfo(defaultValue = "0") val restoredByUser: Boolean = false,
)

@Entity(tableName = "ai_log")
data class AiLog(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val createdAt: Long,
    val provider: String,
    val model: String,
    val sentText: String,
    val rawReply: String?,
    val latencyMs: Long,
    val verdict: String?,
    val error: String?,
)

@Dao
interface RuleDao {
    @Query("SELECT * FROM rule ORDER BY priority, id")
    fun all(): List<RuleRow>

    @Query("SELECT * FROM rule ORDER BY priority, id")
    fun watch(): Flow<List<RuleRow>>

    @Upsert
    fun upsert(vararg rows: RuleRow)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertIfMissing(rows: List<RuleRow>)

    @Query("DELETE FROM rule WHERE id = :id")
    fun delete(id: String)
}

@Dao
interface TargetDao {
    @Query("SELECT * FROM forward_target ORDER BY name, id")
    fun all(): List<TargetRow>

    @Query("SELECT * FROM forward_target ORDER BY name, id")
    fun watch(): Flow<List<TargetRow>>

    @Query("SELECT * FROM forward_target WHERE id = :id")
    fun get(id: String): TargetRow?

    @Upsert
    fun upsert(row: TargetRow)

    @Query("DELETE FROM forward_target WHERE id = :id")
    fun delete(id: String)
}

/** Statuses that count as "forwarded" for the rate limit and the repeated-text loop check. */
private const val DELIVERING = "('QUEUED', 'SENDING', 'SENT', 'FAILED')"

@Dao
interface ForwardLogDao {
    @Insert
    fun insert(row: ForwardLog): Long

    @Query("SELECT * FROM forward_log WHERE id = :id")
    fun get(id: Long): ForwardLog?

    @Query("SELECT * FROM forward_log ORDER BY createdAt DESC, id DESC LIMIT :limit")
    fun watch(limit: Int = 300): Flow<List<ForwardLog>>

    @Query("SELECT * FROM forward_log ORDER BY createdAt DESC, id DESC LIMIT :limit")
    fun latest(limit: Int): List<ForwardLog>

    @Query("SELECT COUNT(*) FROM forward_log WHERE targetId = :targetId AND createdAt >= :since AND status IN $DELIVERING")
    fun countSince(targetId: String, since: Long): Int

    @Query("SELECT COUNT(*) FROM forward_log WHERE bodyHash = :bodyHash AND createdAt >= :since AND status IN $DELIVERING")
    fun countBodySince(bodyHash: String, since: Long): Int

    /** Moves a row on only if it is still in one of the [from] states. Returns the number of rows changed. */
    @Query(
        "UPDATE forward_log SET status = :to, attempt = :attempt, httpCode = :httpCode, error = :error, " +
            "updatedAt = :now WHERE id = :id AND status IN (:from)",
    )
    fun transition(
        id: Long,
        from: List<LogStatus>,
        to: LogStatus,
        attempt: Int,
        httpCode: Int?,
        error: String?,
        now: Long,
    ): Int

    @Query("DELETE FROM forward_log WHERE createdAt < :before")
    fun prune(before: Long)
}

@Dao
interface ShadowLogDao {
    @Insert
    fun insert(row: ShadowLog)

    @Query("SELECT * FROM shadow_log ORDER BY createdAt DESC, id DESC LIMIT :limit")
    fun watch(limit: Int = 300): Flow<List<ShadowLog>>

    @Query("SELECT * FROM shadow_log ORDER BY createdAt DESC, id DESC LIMIT :limit")
    fun latest(limit: Int): List<ShadowLog>

    @Query("DELETE FROM shadow_log WHERE createdAt < :before")
    fun prune(before: Long)
}

@Dao
interface VerdictDao {
    @Upsert
    fun upsert(row: MessageVerdict)

    @Query("UPDATE message_verdict SET userOverride = :override WHERE threadId = :threadId AND action = 'BLOCK'")
    fun overrideThread(threadId: Long, override: String)
}

@Dao
interface ThreadStateDao {
    @Query("SELECT * FROM thread_state WHERE threadId = :threadId")
    fun get(threadId: Long): ThreadState?

    @Upsert
    fun upsert(row: ThreadState)

    @Query("SELECT threadId FROM thread_state WHERE hidden = 1")
    fun hiddenIds(): List<Long>

    @Query("SELECT * FROM thread_state WHERE hidden = 1 ORDER BY updatedAt DESC")
    fun watchHidden(): Flow<List<ThreadState>>
}

@Database(
    entities = [
        RuleRow::class, TargetRow::class, ForwardLog::class, ShadowLog::class,
        MessageVerdict::class, ThreadState::class, AiLog::class,
    ],
    version = 3,
    exportSchema = true,
)
abstract class SmartDb : RoomDatabase() {
    abstract fun rules(): RuleDao
    abstract fun targets(): TargetDao
    abstract fun forwardLog(): ForwardLogDao
    abstract fun shadowLog(): ShadowLogDao
    abstract fun verdicts(): VerdictDao
    abstract fun threads(): ThreadStateDao

    companion object {
        /** A separate file from Fossify's messages.db, so upstream schema changes never touch our data. */
        fun open(context: Context): SmartDb = Room.databaseBuilder(context, SmartDb::class.java, "smart.db")
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
            .build()

        /** Phase 2: thread_state describes why a conversation is hidden. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE thread_state ADD COLUMN sender TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE thread_state ADD COLUMN reason TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE thread_state ADD COLUMN snippet TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE thread_state ADD COLUMN restoredByUser INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** The shadow log becomes the activity log of both modes. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE shadow_log ADD COLUMN mode TEXT NOT NULL DEFAULT 'SHADOW'")
                db.execSQL("ALTER TABLE shadow_log ADD COLUMN forwardNote TEXT NOT NULL DEFAULT ''")
            }
        }
    }
}
