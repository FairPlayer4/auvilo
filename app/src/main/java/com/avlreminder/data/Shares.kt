package com.avlreminder.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import java.time.Instant

enum class ShareState {
    /** Another person wants to share; nothing exists here yet. */
    INVITED,
    ACTIVE,
    /** Declined here; the other person does not learn it. */
    DECLINED,
    /** The reminder was deleted here; it stays with the other person and does not come back. */
    ENDED,
}

/** Why the comparison of a share rests; the reminder goes on here either way. */
enum class ShareProblem {
    /** The operations from the server do not fit together (backend B3-5). */
    LOG,
    /** The server no longer knows the share, or this account in it. */
    GONE,
    /** Shared with X-Wing, which this phone cannot open (older than Android 17, backend E-B3e-7). */
    XWING,
}

/**
 * A reminder shared with another person (design.md 18), or an invitation to one. It goes into the
 * backup together with the reminder; the key of the share does not, every device fetches it again.
 * [title] and [base] are private like the reminder itself and never go into a log.
 */
@Entity(tableName = "share", indices = [Index(value = ["account", "share"], unique = true), Index("reminderId")])
data class ShareEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** The id on the server. */
    val share: String,
    /** The own account it belongs to; another account on this phone does not touch it. */
    val account: String,
    val partner: String,
    /** Null for an invitation. No foreign key: the share outlives the deleted reminder ([ShareState.ENDED]). */
    val reminderId: Long? = null,
    val state: ShareState,
    /** Without post-quantum protection: a device is older than Android 17. */
    val classic: Boolean = false,
    val problem: ShareProblem? = null,
    /** The last operation of the server read here. */
    val number: Long = 0,
    /** Not all of it could be taken over (a session runs): the next comparison takes it all again. */
    @ColumnInfo(defaultValue = "0") val incomplete: Boolean = false,
    /** The last comparison that worked, to the hour ([ShareDao.synced]); null: none yet. */
    val syncedAt: Instant? = null,
    /**
     * The row comes from a restored backup, set by restoring itself (`MarkRestored`). KRITISCH: own
     * operations that came after the backup are unknown here, not taken back (backend E-B3e-4).
     * [ShareDao.known] ends it.
     */
    @ColumnInfo(defaultValue = "0") val fromBackup: Boolean = false,
    /** The occurrence that was open then; the next one is compared again even without news. */
    val appliedTo: Long? = null,
    /**
     * The shared part (`ShareCodec`) both phones agree on. What differs from it here is still to be
     * sent: that is the queue, it cannot get out of step with the reminder. Null: nothing sent yet.
     */
    val base: String? = null,
    /** Of an invitation, for the card. */
    val title: String? = null,
    val createdAt: Instant,
)

@Dao
interface ShareDao {
    @Query("SELECT * FROM share ORDER BY id")
    fun observe(): Flow<List<ShareEntity>>

    @Query("SELECT * FROM share WHERE account = :account ORDER BY id")
    suspend fun of(account: String): List<ShareEntity>

    /** The shared reminders of any account. */
    @Query("SELECT * FROM share WHERE state = 'ACTIVE' AND reminderId IS NOT NULL ORDER BY id")
    suspend fun active(): List<ShareEntity>

    @Query("SELECT * FROM share WHERE id = :id")
    suspend fun byId(id: Long): ShareEntity?

    @Insert
    suspend fun insert(share: ShareEntity): Long

    @Update
    suspend fun update(share: ShareEntity)

    /** What was sent; the rest of the row stays as it is now. */
    @Query("UPDATE share SET base = :base WHERE id = :id AND state = 'ACTIVE'")
    suspend fun sent(id: Long, base: String)

    /**
     * After a restored backup the log is read up to [number]: from here on own operations count as
     * sent again. Nothing is taken over yet, so the row stays `incomplete`.
     */
    @Query("UPDATE share SET fromBackup = 0, incomplete = 1, number = :number WHERE id = :id")
    suspend fun known(id: Long, number: Long)

    /** A comparison without news worked. */
    @Query("UPDATE share SET syncedAt = :at WHERE id = :id")
    suspend fun synced(id: Long, at: Instant)

    /** The contact is deleted: nothing of the person can be checked any more, so nothing is compared. */
    @Query("UPDATE share SET state = 'ENDED', title = NULL, base = NULL WHERE partner = :partner AND state IN ('ACTIVE', 'INVITED')")
    fun endWith(partner: String)

    /** After "Konto löschen": the server has none of them any more. */
    @Query("DELETE FROM share WHERE account = :account")
    suspend fun deleteOf(account: String)
}
