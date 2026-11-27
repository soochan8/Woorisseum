package com.woorisseum.core.domain.shopping

import com.woorisseum.core.domain.household.HouseholdProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** 입력 내용 없이 편집 중인 항목·입력칸만 임시로 알린다. 저장 잠금으로 사용하지 않는다. */
enum class ShoppingEditingField { Name, Category, Quantity, Memo }
data class ShoppingEditingTarget(val itemId: String, val field: ShoppingEditingField? = null)
data class ShoppingParticipant(val profile: HouseholdProfile, val target: ShoppingEditingTarget?)
enum class ShoppingPresenceConnection { Connecting, Live, Reconnecting, Unavailable }
data class ShoppingPresence(val connection: ShoppingPresenceConnection, val participants: List<ShoppingParticipant> = emptyList())

interface ShoppingPresenceRepository {
    /** 수집 중에만 접속을 알린다. 수집 취소 시 알림과 채널을 정리한다. 입력 내용은 전달하지 않는다. */
    fun observe(scope: ShoppingScope.Shared, target: StateFlow<ShoppingEditingTarget?>): Flow<ShoppingPresence>
}
