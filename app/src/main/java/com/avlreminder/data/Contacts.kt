package com.avlreminder.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import java.time.Instant

/**
 * A contact for sharing (B3d, E-B3d-4): the other person's account, the fingerprint from the
 * scanned QR code and the bundle last checked against it. [name] is what the person typed at the
 * scan; it stays on the own devices and in the backup, the server only knows the account.
 * Private like reminder contents: [name] never goes into a log.
 */
@Entity(tableName = "contact", indices = [Index(value = ["account"], unique = true)])
class ContactEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val account: String,
    val fingerprint: String,
    val bundle: ByteArray,
    val name: String,
    val addedAt: Instant,
)

/**
 * Not suspending where `protokoll` reads and writes (`KontaktAblage` is synchronous): those run
 * off the main thread, in the steps of the cloud backup.
 */
@Dao
interface ContactDao {
    @Query("SELECT * FROM contact ORDER BY name COLLATE NOCASE, account")
    fun observe(): Flow<List<ContactEntity>>

    @Query("SELECT * FROM contact ORDER BY id")
    fun all(): List<ContactEntity>

    @Insert
    fun insert(contact: ContactEntity): Long

    @Query("UPDATE contact SET fingerprint = :fingerprint, bundle = :bundle WHERE account = :account")
    fun setKeys(account: String, fingerprint: String, bundle: ByteArray)

    @Query("UPDATE contact SET name = :name WHERE account = :account")
    fun rename(account: String, name: String): Int

    @Query("DELETE FROM contact WHERE account = :account")
    fun delete(account: String): Int
}
