package com.woorisseum.core.data.local

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Insert
import kotlinx.coroutines.flow.Flow

@Dao
internal interface ExpenseDao {
    @Insert
    suspend fun insert(expense: ExpenseEntity)

    @Query("SELECT * FROM expenses WHERE id = :id")
    suspend fun findById(id: String): ExpenseEntity?

    /** 읽은 버전과 일치할 때만 변경한다. 전체 교체 INSERT·REPLACE는 사용하지 않는다. */
    @Query("""
        UPDATE expenses SET amount = :amount, dateEpochDay = :dateEpochDay,
            merchant = :merchant, category = :category, paymentType = :paymentType,
            cardId = :cardId, cardName = :cardName, cardIssuer = :cardIssuer,
            memo = :memo, spenderId = :spenderId, spenderName = :spenderName,
            spenderEmoji = :spenderEmoji, tags = :tags, cardOwnerSnapshot = :cardOwnerSnapshot, revision = revision + 1
        WHERE id = :id AND revision = :expectedRevision
    """)
    suspend fun update(
        id: String, expectedRevision: Long, amount: Long, dateEpochDay: Long,
        merchant: String?, category: String, paymentType: String,
        cardId: String?, cardName: String?, cardIssuer: String?, memo: String?,
        spenderId: String?, spenderName: String?, spenderEmoji: String?, tags: String, cardOwnerSnapshot: String?,
    ): Int

    @Query("DELETE FROM expenses WHERE id=:id AND householdId IS NULL AND revision=:expectedRevision")
    suspend fun deletePersonal(id: String, expectedRevision: Long): Int

    @Query("UPDATE expenses SET tags=:tags, revision=revision+1 WHERE id=:id AND householdId IS NULL AND revision=:expectedRevision")
    suspend fun setPersonalTags(id: String, tags: String, expectedRevision: Long): Int

    @androidx.room3.Upsert suspend fun cache(row: ExpenseEntity)
    @Query("DELETE FROM expenses WHERE id=:id AND householdId IS NOT NULL")
    suspend fun deleteCached(id: String)
    @Query("SELECT * FROM expenses WHERE householdId=:householdId AND cacheUserId=:userId")
    suspend fun cached(userId: String, householdId: String): List<ExpenseEntity>
    @Query("SELECT * FROM expenses WHERE householdId IS NULL OR (householdId=:householdId AND cacheUserId=:userId) ORDER BY dateEpochDay DESC, id DESC")
    fun observeVisible(userId: String, householdId: String): Flow<List<ExpenseEntity>>

    /** 시작일 포함·종료일 제외. 월별 조회와 기간 검색에 같은 경계를 사용한다. */
    @Query("SELECT * FROM expenses WHERE householdId IS NULL AND dateEpochDay >= :startInclusive AND dateEpochDay < :endExclusive ORDER BY dateEpochDay DESC, id DESC")
    fun observeExpenses(startInclusive: Long, endExclusive: Long): Flow<List<ExpenseEntity>>
}
