package com.woorisseum.core.domain.transaction.finance

import com.woorisseum.core.domain.common.AppResult
import com.woorisseum.core.domain.common.AppError
import kotlinx.coroutines.flow.StateFlow

/** 기록의 저장 범위다. 개인 기록은 공유 전까지 기기에만 남는다. */
sealed interface FinanceScope {
    data object Personal : FinanceScope
    data class Shared(val householdId: String) : FinanceScope
}

data class FinanceWorkspace(val userId: String?, val scope: FinanceScope, val cached: Boolean = false)

/** 이벤트 구독과 최신 스냅샷 확인 결과다. UI 문구나 SDK 상태를 노출하지 않는다. */
data class FinanceSyncState(val workspace: FinanceWorkspace? = null, val error: AppError? = null)

interface FinanceWorkspaceRepository {
    val syncState: StateFlow<FinanceSyncState>
    /** 앱 전경 수명 동안 호출하며 취소 시 구독·재시도 작업을 모두 해제한다. */
    suspend fun synchronize()
    /** 연결 조회 실패는 기존에 확인한 범위만 사용한다. 쓰기는 서버에서 범위를 다시 확인한다. */
    suspend fun load(): AppResult<FinanceWorkspace>
    /** 온라인 공동 기록을 재조회한다. 오프라인 쓰기 큐가 아닌 결과 미확정 요청만 재확인한다. */
    suspend fun refresh(): AppResult<Unit>
}
