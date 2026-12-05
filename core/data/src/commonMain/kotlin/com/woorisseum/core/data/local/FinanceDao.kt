package com.woorisseum.core.data.local

import androidx.room3.*

@Entity(tableName = "finance_workspaces_local")
internal data class FinanceWorkspaceEntity(@PrimaryKey val userId: String, val householdId: String?)

/** 전송 전 확정한 입력을 보관한다. 한 사용자에게 결과 미확정 요청은 하나만 허용한다. */
@Entity(tableName = "finance_pending")
internal data class FinancePendingEntity(@PrimaryKey val userId: String, val householdId: String,
    val requestId: String, val operation: String, val payload: String)

@Dao
internal interface FinanceDao {
    @Query("SELECT * FROM finance_workspaces_local WHERE userId=:userId")
    suspend fun workspace(userId: String): FinanceWorkspaceEntity?
    @Upsert suspend fun saveWorkspace(row: FinanceWorkspaceEntity)
    @Query("SELECT * FROM finance_pending WHERE userId=:userId")
    suspend fun pending(userId: String): FinancePendingEntity?
    @Insert suspend fun insertPending(row: FinancePendingEntity)
    @Query("DELETE FROM finance_pending WHERE userId=:userId AND requestId=:requestId")
    suspend fun clearPending(userId: String, requestId: String)
}
