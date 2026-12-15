package com.woorisseum.core.data.local

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.Query

@Dao
internal interface ShoppingTripDao {
    @Query("SELECT COUNT(*) FROM shopping_trip_deletions WHERE tripId=:id") suspend fun deleted(id: String): Int
    @Insert suspend fun markDeleted(value: ShoppingTripDeletionEntity)
    @Query("DELETE FROM shopping_trip_receipts WHERE tripId=:id") suspend fun deleteReceipt(id: String)
    @Query("DELETE FROM shopping_trip_titles WHERE tripId=:id") suspend fun deleteTitle(id: String)
    @Query("DELETE FROM shopping_trip_items WHERE tripId=:id") suspend fun deleteItems(id: String)
    @Query("DELETE FROM shopping_trips WHERE id=:id") suspend fun deleteTrip(id: String): Int
    @Query("SELECT * FROM shopping_trip_receipts WHERE tripId=:id") suspend fun receipt(id: String): ShoppingTripReceiptEntity?
    @Insert suspend fun insertReceipt(value: ShoppingTripReceiptEntity)
    @Query("UPDATE shopping_trip_receipts SET payloadCipher=:payload,revision=revision+1 WHERE tripId=:id AND revision=:expectedRevision")
    suspend fun updateReceipt(id: String, payload: String, expectedRevision: Long): Int
    @Query("SELECT * FROM shopping_trips WHERE id=:id") suspend fun trip(id: String): ShoppingTripEntity?
    @Query("SELECT * FROM shopping_trip_titles WHERE tripId=:id") suspend fun title(id: String): ShoppingTripTitleEntity?
    @Query("SELECT COALESCE(SUM(revision),0) FROM (SELECT revision FROM shopping_trip_titles UNION ALL SELECT revision FROM shopping_trip_receipts)") suspend fun titleChanges(): Long
    @Insert suspend fun insertTitle(value: ShoppingTripTitleEntity)
    @Query("UPDATE shopping_trip_titles SET titleCipher=:title,revision=revision+1 WHERE tripId=:id AND revision=:expectedRevision")
    suspend fun rename(id: String, title: String?, expectedRevision: Long): Int

    @Insert suspend fun insertTrip(value: ShoppingTripEntity)
    @Insert suspend fun insertItems(values: List<ShoppingTripItemEntity>)
    @Query("SELECT COUNT(*) FROM shopping_trips") suspend fun count(): Long
    @Query("SELECT * FROM shopping_trips WHERE :beforeAt IS NULL OR completedAt < :beforeAt OR (completedAt = :beforeAt AND id < :beforeId) ORDER BY completedAt DESC, id DESC LIMIT :limit")
    suspend fun page(beforeAt: Long?, beforeId: String?, limit: Int): List<ShoppingTripEntity>
    @Query("SELECT * FROM shopping_trip_items WHERE tripId = :tripId ORDER BY position, itemId")
    suspend fun items(tripId: String): List<ShoppingTripItemEntity>
}
