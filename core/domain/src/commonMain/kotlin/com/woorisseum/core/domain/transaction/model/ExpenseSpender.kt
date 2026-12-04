package com.woorisseum.core.domain.transaction.model

import com.woorisseum.core.domain.household.ProfileEmoji

/** 사용자 ID로 귀속하며, 프로필 변경·연결 해제 후에도 당시 표시 정보를 보존한다. */
data class ExpenseSpender(val userId: String, val name: String?, val emoji: ProfileEmoji?)
