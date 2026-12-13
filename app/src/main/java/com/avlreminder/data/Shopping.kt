package com.avlreminder.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import androidx.room.withTransaction
import com.avlreminder.core.rules.ShoppingAdd
import com.avlreminder.core.rules.ShoppingItem
import com.avlreminder.core.rules.ShoppingList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant

/** One item of the shopping list (Anf. 7.23 E0). Private like reminder contents: never in the log. */
@Entity(tableName = "shopping_item")
data class ShoppingItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    val addedAt: Instant,
    val doneAt: Instant? = null,
) {
    fun toModel() = ShoppingItem(id, text, addedAt, doneAt)

    companion object {
        fun of(item: ShoppingItem) = ShoppingItemEntity(item.id, item.text, item.addedAt, item.doneAt)
    }
}

@Dao
interface ShoppingDao {
    @Query("SELECT * FROM shopping_item")
    fun observe(): Flow<List<ShoppingItemEntity>>

    @Query("SELECT * FROM shopping_item")
    suspend fun all(): List<ShoppingItemEntity>

    @Query("SELECT * FROM shopping_item WHERE id = :id")
    suspend fun item(id: Long): ShoppingItemEntity?

    @Insert
    suspend fun insert(item: ShoppingItemEntity): Long

    @Update
    suspend fun update(item: ShoppingItemEntity)

    @Query("DELETE FROM shopping_item WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM shopping_item WHERE doneAt IS NOT NULL")
    suspend fun deleteDone(): Int
}

/**
 * The shopping list on top of Room. One at a time with a lock and in a transaction, so two quick
 * adds of the same text cannot both see "not there yet" (E0c).
 */
class ShoppingStore(private val db: AvlDatabase, private val now: () -> Instant) {
    private val dao = db.shopping()
    private val lock = Mutex()

    fun observe(): Flow<List<ShoppingItem>> = dao.observe().map { l -> l.map { it.toModel() } }

    suspend fun add(text: String): ShoppingAdd = lock.withLock {
        db.withTransaction {
            val result = ShoppingList.add(dao.all().map { it.toModel() }, text, now())
            when (result) {
                is ShoppingAdd.New -> return@withTransaction ShoppingAdd.New(result.item.copy(id = dao.insert(ShoppingItemEntity.of(result.item))))
                is ShoppingAdd.Reopened -> dao.update(ShoppingItemEntity.of(result.item))
                ShoppingAdd.Blank, is ShoppingAdd.AlreadyOpen -> {}
            }
            result
        }
    }

    /** Ticks off or puts back; a second call with the same [done] changes nothing (E0b). */
    suspend fun setDone(id: Long, done: Boolean) = lock.withLock {
        db.withTransaction {
            val item = dao.item(id)?.toModel() ?: return@withTransaction
            val changed = ShoppingList.setDone(item, done, now())
            if (changed != item) dao.update(ShoppingItemEntity.of(changed))
        }
    }

    suspend fun delete(id: Long) = lock.withLock { dao.delete(id) }

    /** "Erledigte entfernen" (E0d): only the ticked-off ones. */
    suspend fun deleteDone(): Int = lock.withLock { dao.deleteDone() }
}
