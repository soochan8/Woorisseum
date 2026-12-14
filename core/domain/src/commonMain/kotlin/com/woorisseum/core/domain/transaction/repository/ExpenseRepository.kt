package com.woorisseum.core.domain.transaction.repository

import com.woorisseum.core.domain.common.AppResult
import com.woorisseum.core.domain.transaction.model.Expense
import com.woorisseum.core.domain.transaction.model.NewExpense
import com.woorisseum.core.domain.transaction.search.ExpenseSearch
import kotlinx.coroutines.flow.Flow
import kotlinx.datetime.YearMonth

/**
 * 지출 기능이 사용하는 등록·조회 계약이다. 로컬 DB나 서버를 사용하는 구현은 core:data에 둔다.
 * 예상 가능한 저장소 실패는 AppResult.Failure로 전달하고, 코루틴 취소는 그대로 전파한다.
 */
interface ExpenseRepository {
    /** 같은 범위 최대 100건을 전부 성공 또는 전부 취소한다. 재시도는 입력·requestId를 유지한다. */
    suspend fun updateExpenses(targets: List<com.woorisseum.core.domain.transaction.model.ExpenseBatchTarget>,
        scope: com.woorisseum.core.domain.transaction.finance.FinanceScope,
        patch: com.woorisseum.core.domain.transaction.model.ExpenseBatchPatch, requestId: String): AppResult<Unit>

    /**
     * 양의 정수 금액을 등록한다. 미래 날짜는 허용하며 사용처·메모는 공백 정리 후 미입력을 null로 저장한다.
     * 잘못된 금액·선택 불가능한 카드는 InvalidInput이다. 카드 표시값은 현재 등록 정보로 확정한다.
     * 새 ID와 저장 범위의 초기 revision(개인 0·공동 1)을 부여하고 성공한 등록은 목록 구독에 반영한다.
     * 공동 저장은 논리적 저장마다 고정한 requestId가 필수다. 응답 유실 시 입력·requestId를 유지한다.
     */
    suspend fun addExpense(input: NewExpense): AppResult<Expense>

    /** 상세 화면에서 현재 기록의 변경·삭제도 관찰한다. 편집 초안은 이 스트림으로 교체하지 않는다. */
    fun observeExpense(id: String): Flow<AppResult<Expense>> = kotlinx.coroutines.flow.flow { emit(getExpense(id)) }

    /** 항목이 없으면 NotFound, 저장소 오류는 Storage로 구분한다. */
    suspend fun getExpense(id: String): AppResult<Expense>

    /**
     * 조회 당시 revision을 비교해 갱신한다. 대상 없음은 NotFound, 버전 불일치는 Conflict다.
     * 성공 시 ID는 유지하고 revision을 1 증가시킨다. 음수·증가 불가 버전은 InvalidInput이다.
     * 원래 카드 ID를 유지하면 과거 카드 스냅샷을 보존하며, 다른 카드는 현재 등록되어 있어야 한다.
     */
    suspend fun updateExpense(id: String, input: NewExpense, expectedRevision: Long): AppResult<Expense>

    /**
     * 화면에서 확인한 버전만 삭제한다. 공동 기록은 서버 삭제가 확인된 뒤 캐시에서 제거한다.
     * 이미 없는 기록은 성공, 다른 수정이 먼저 반영됐으면 Conflict다. 카드 등록 정보는 삭제하지 않는다.
     * 응답 유실 시 같은 requestId·범위·버전을 사용해 재확인한다.
     */
    suspend fun deleteExpense(id: String, scope: com.woorisseum.core.domain.transaction.finance.FinanceScope,
        expectedRevision: Long, requestId: String): AppResult<Unit>

    /** 금액·사용처 등은 그대로 두고 태그만 조건부 수정한다. 미확정 재시도는 같은 requestId를 사용한다. */
    suspend fun setExpenseTags(id: String, scope: com.woorisseum.core.domain.transaction.finance.FinanceScope,
        tags: Set<com.woorisseum.core.domain.transaction.model.ExpenseTag>, expectedRevision: Long, requestId: String): AppResult<Expense>

    /**
     * 기간·검색어·분류·결제수단을 모두 만족하는 목록을 관찰한다. 날짜 종료일은 포함한다.
     * month와 기간이 모두 있으면 교집합이다. start > endInclusive 입력은 InvalidInput이다.
     * 정렬·빈 목록·오류·취소 계약은 월별 관찰과 같다.
     */
    fun observeExpenses(search: ExpenseSearch): Flow<AppResult<List<Expense>>>

    /**
     * 구독 시점의 월별 목록과 이후 변경된 전체 목록을 거래 날짜 내림차순으로 전달한다. 같은 날짜는 ID 내림차순이다.
     * 내역이 없으면 Success(emptyList())이며, 날짜의 연·월이 month와 일치하는 지출만 포함한다.
     * 예상 가능한 조회 실패는 Failure를 전달한 뒤 종료하며, 재시도는 다시 구독하는 방식이다.
     */
    fun observeExpenses(month: YearMonth): Flow<AppResult<List<Expense>>>
}
