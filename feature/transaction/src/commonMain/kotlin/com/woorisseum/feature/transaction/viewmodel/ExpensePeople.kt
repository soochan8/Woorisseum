package com.woorisseum.feature.transaction.viewmodel

import com.woorisseum.core.domain.auth.SessionRepository
import com.woorisseum.core.domain.common.AppResult
import com.woorisseum.core.domain.household.HouseholdRepository
import com.woorisseum.core.domain.household.HouseholdProfile
import com.woorisseum.core.domain.transaction.model.ExpenseSpender
import com.woorisseum.core.domain.transaction.model.PaymentMethod
import com.woorisseum.core.domain.transaction.model.spenderFor
import com.woorisseum.feature.transaction.model.ExpenseFormUiState

internal data class ExpensePeople(val currentUserId: String?, val members: List<ExpenseSpender>, val failed: Boolean)

/** 인증이 가능하면 프로필 조회 실패 중에도 자신의 ID로 기록한다. 다른 사용자로 대체하지 않는다. */
internal suspend fun loadExpensePeople(session: SessionRepository, household: HouseholdRepository): ExpensePeople {
    val auth = session.ensureSession()
    if (auth !is AppResult.Success) return ExpensePeople(null, emptyList(), true)
    val id = auth.data.userId
    val result = household.load()
    if (result !is AppResult.Success) return ExpensePeople(id, listOf(ExpenseSpender(id, null, null)), true)
    val snapshot = result.data
    val own = snapshot.profile?.toSpender() ?: ExpenseSpender(id, null, null)
    val members = (listOf(own) + snapshot.household?.members.orEmpty().map { it.toSpender() }).distinctBy { it.userId }
    return ExpensePeople(id, members, false)
}

private fun HouseholdProfile.toSpender() = ExpenseSpender(userId, name, emoji)

/** 기존 선택을 유지하고, 신규 입력의 미선택 상태에만 등록자를 기본 적용한다. */
internal fun ExpenseFormUiState.withPeople(people: ExpensePeople, defaultToSelf: Boolean): ExpenseFormUiState {
    val manual = manualSpender ?: spender?.takeIf { paymentMethod !is PaymentMethod.Card }
        ?: if (defaultToSelf) people.members.firstOrNull { it.userId == people.currentUserId } else null
    val selected = if (canEditCardSpender && paymentMethod is PaymentMethod.Card) spender ?: paymentMethod.owner
        else paymentMethod?.spenderFor(manual) ?: manual.takeIf { paymentMethod !is PaymentMethod.Card }
    return copy(spender = selected, manualSpender = manual,
        availableSpenders = (people.members + listOfNotNull(selected)).distinctBy { it.userId },
        spenderLoading = false, spenderLoadFailed = people.failed)
}
