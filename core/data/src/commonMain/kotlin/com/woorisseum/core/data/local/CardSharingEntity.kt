package com.woorisseum.core.data.local

import androidx.room3.*

/** 원본을 삭제하지 않고 공동 카드로 연결한다. 요청 ID·입력은 응답 미확정 동안 고정한다. */
@Entity(tableName = "card_sharing_links", primaryKeys = ["localCardId", "userId", "householdId"],
    indices = [Index(value = ["sharedCardId"])])
internal data class CardSharingEntity(val localCardId: String, val userId: String, val householdId: String,
    val requestId: String, val payload: String, val sharedCardId: String? = null)

@Dao
internal interface CardSharingDao {
    @Query("SELECT * FROM card_sharing_links WHERE localCardId=:cardId AND userId=:userId AND householdId=:householdId")
    suspend fun find(cardId: String, userId: String, householdId: String): CardSharingEntity?
    @Insert suspend fun insert(link: CardSharingEntity)
    @Query("UPDATE card_sharing_links SET sharedCardId=:sharedId WHERE localCardId=:cardId AND userId=:userId AND householdId=:householdId AND requestId=:requestId")
    suspend fun complete(cardId: String, userId: String, householdId: String, requestId: String, sharedId: String): Int
    @Query("DELETE FROM card_sharing_links WHERE localCardId=:cardId AND userId=:userId AND householdId=:householdId AND sharedCardId IS NULL")
    suspend fun removeUncommitted(cardId: String, userId: String, householdId: String)
    @Query("SELECT localCardId FROM card_sharing_links WHERE sharedCardId=:sharedId LIMIT 1")
    suspend fun materialOrigin(sharedId: String): String?
}
