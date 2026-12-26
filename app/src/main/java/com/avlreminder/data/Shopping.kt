package com.avlreminder.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.time.Instant

/**
 * The shopping list of V1.4a2 to V1.4a4. It left the app (Anf. 7.23, 2026-12-26); the table stays with
 * its rows, so there is no migration and older backups stay readable. Nothing reads or writes it.
 */
@Entity(tableName = "shopping_item")
data class ShoppingItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    val addedAt: Instant,
    val doneAt: Instant? = null,
)
