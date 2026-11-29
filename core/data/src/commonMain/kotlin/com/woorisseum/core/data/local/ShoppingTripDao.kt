package com.woorisseum.core.data.local

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.Query

@Dao
internal interface ShoppingTripDao {
    @Insert suspend fun insertTrip(value: ShoppingTripEntity)
    @Insert suspend fun insertItems(values: List<ShoppingTripItemEntity>)
    @Query("SELECT COUNT(*) FROM shopping_trips") suspend fun count(): Long
    @Query("SELECT * FROM shopping_trips WHERE :beforeAt IS NULL OR completedAt < :beforeAt OR (completedAt = :beforeAt AND id < :beforeId) ORDER BY completedAt DESC, id DESC LIMIT :limit")
    suspend fun page(beforeAt: Long?, beforeId: String?, limit: Int): List<ShoppingTripEntity>
    @Query("SELECT * FROM shopping_trip_items WHERE tripId = :tripId ORDER BY position, itemId")
    suspend fun items(tripId: String): List<ShoppingTripItemEntity>
}
