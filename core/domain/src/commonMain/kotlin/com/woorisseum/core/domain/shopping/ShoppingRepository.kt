package com.woorisseum.core.domain.shopping

import com.woorisseum.core.domain.common.AppResult
import kotlinx.coroutines.flow.Flow

/** 개인 목록과 특정 공유 공간을 구분하는 업무 범위다. 저장 기술을 도메인 계약에 노출하지 않는다. */
sealed interface ShoppingScope {
    data object Personal : ShoppingScope
    data class Shared(val householdId: String) : ShoppingScope
}
/** 공유 목록의 변경 알림 연결 상태다. 저장 성공 여부와 구분한다. */
enum class ShoppingConnection { NotShared, Connecting, Live, Reconnecting }

/** 현재 분류·물품과 이 목록을 조회한 업무 범위를 같은 스냅샷으로 전달한다. */
data class ShoppingList(val categories: List<ShoppingCategoryDefinition>, val items: List<ShoppingItem>,
    val scope: ShoppingScope = ShoppingScope.Personal,
    val connection: ShoppingConnection = if (scope == ShoppingScope.Personal) ShoppingConnection.NotShared else ShoppingConnection.Connecting,
    val canFinish: Boolean = false, val tripCount: Long = 0, val historyRevision: Long = 0)
data class ShoppingItemInput(val name: String, val quantity: String? = null, val memo: String? = null,
    val category: ShoppingCategory? = null)

interface ShoppingRepository {
    /** 삭제 직전 제목·영수증 버전을 확인하고, 같은 요청 재전송은 중복 삭제하지 않는다. */
    suspend fun deleteTrip(scope: ShoppingScope, tripId: String, titleRevision: Long, receiptRevision: Long, requestId: String): AppResult<Unit>
    /** 확정한 영수증 스냅샷만 원자적으로 저장한다. 기존 기록의 보완은 영수증 버전을 비교한다. */
    suspend fun saveReceipt(scope: ShoppingScope, input: com.woorisseum.core.domain.shopping.receipt.SaveShoppingReceipt): AppResult<Unit>
    /** 최초 한 번만 기본 분류를 저장한다. 모두 삭제한 뒤에도 다시 생성하지 않는다. */
    suspend fun initializeCategories(defaults: List<ShoppingCategoryDefinition>): AppResult<Unit>
    /** 개인 DB 조회 실패는 종료한다. 공유 목록은 활성 수집 동안 실시간 구독·읽기 재시도를 유지한다. */
    fun observeList(): Flow<AppResult<ShoppingList>>
    /** 확인했던 ID 중 아직 구매 완료인 항목만 기록 저장·목록 정리를 하나로 확정한다. */
    suspend fun finishShopping(confirmedIds: Set<String>, scope: ShoppingScope = ShoppingScope.Personal): AppResult<Unit>
    suspend fun loadHistory(scope: ShoppingScope, before: ShoppingHistoryCursor? = null, limit: Int = 20): AppResult<ShoppingHistoryPage>
    /** 목록 페이지와 독립적으로 ID로 조회한다. 없는 기록은 NotFound다. */
    suspend fun loadTrip(scope: ShoppingScope, tripId: String): AppResult<ShoppingTrip>
    /** 제목만 조건부 수정한다. 비우면 날짜 제목으로 복원하며 같은 미확정 요청은 그대로 재시도한다. */
    suspend fun renameTrip(scope: ShoppingScope, tripId: String, title: String?, expectedRevision: Long): AppResult<Unit>
    suspend fun addItem(input: ShoppingItemInput, scope: ShoppingScope = ShoppingScope.Personal): AppResult<Unit>
    /** 내용 revision만 비교하고 구매 상태는 유지한다. 중복 이름·동시 수정은 Conflict다. */
    suspend fun updateItem(id: String, input: ShoppingItemInput, expectedRevision: Long, scope: ShoppingScope = ShoppingScope.Personal): AppResult<Unit>
    suspend fun setPurchased(id: String, purchased: Boolean, expectedRevision: Long = 0, scope: ShoppingScope = ShoppingScope.Personal): AppResult<Unit>
    /** 이미 없는 항목의 삭제도 성공이다. */
    suspend fun deleteItem(id: String, expectedRevision: Long = 0, scope: ShoppingScope = ShoppingScope.Personal): AppResult<Unit>
    suspend fun addCategory(name: String, scope: ShoppingScope = ShoppingScope.Personal): AppResult<Unit>
    suspend fun renameCategory(category: ShoppingCategory, name: String, expectedRevision: Long, scope: ShoppingScope = ShoppingScope.Personal): AppResult<Unit>
    /** 현재 물품만 미분류로 옮기며 삭제와 이동은 함께 확정된다. */
    suspend fun deleteCategory(category: ShoppingCategory, expectedRevision: Long, expectedItemCount: Int? = null, scope: ShoppingScope = ShoppingScope.Personal): AppResult<Unit>
    /** 전체 배열 대신 이동 의도를 적용해 다른 변경을 덮어쓰지 않는다. */
    suspend fun moveCategory(category: ShoppingCategory, before: ShoppingCategory?, scope: ShoppingScope = ShoppingScope.Personal): AppResult<Unit>
}
