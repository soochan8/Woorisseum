package com.woorisseum.core.domain.common

/** data가 외부 구현의 실패를 변환하는 공통 오류 계약이다. 표시 문구는 feature가 결정한다. */
sealed interface AppError {
    data class Finance(val reason: FinanceFailure) : AppError
    data class Shopping(val reason: ShoppingFailure) : AppError
    data class Invitation(val reason: InvitationFailure) : AppError
    /** 서버 통신·인증 실패를 외부 예외 없이 전달한다. */
    data class Remote(val reason: RemoteFailure) : AppError

    /** 저장소에서 데이터를 읽거나 기록하지 못한 경우다. */
    data object Storage : AppError

    /** 조회·수정하려는 대상이 없다. */
    data object NotFound : AppError

    /** 조회 이후 다른 수정이 반영되어 현재 초안으로 덮어쓸 수 없다. */
    data object Conflict : AppError

    /** 업무 규칙에 맞지 않는 입력이나 더 이상 선택할 수 없는 참조다. */
    data object InvalidInput : AppError
}

/** UI 문구가 아닌 원격 작업 실패의 의미다. */
enum class RemoteFailure { Network, Authentication, Permission, RateLimited, Unavailable, InvalidResponse, Configuration }

/** 서버의 초대 업무 실패를 SDK 코드와 분리한다. */
enum class InvitationFailure {
    ProfileRequired, NotFound, Self, Used, Revoked, Expired, Full, AlreadyConnected, CurrentHouseholdHasData, IssuanceResultUnavailable
}

/** 장보기 저장 경계에서 사용자가 복구해야 하는 업무 실패다. */
enum class ShoppingFailure { NothingToFinish, ScopeChanged, CategoryUsageChanged, PendingWrite, SavedRefreshFailed, DuplicateName, InitializationRequired, InitializationConflict }

/** 공유 범위 변경과 결과 미확정 저장은 일반 입력 오류와 구분한다. */
enum class FinanceFailure { ScopeChanged, PendingWrite, ServerUpdateRequired }
