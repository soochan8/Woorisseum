package com.woorisseum.feature.shopping.model

/** 연결부가 제공할 표시용 스냅샷이다. 접속·편집·최근 변경을 구분하며 잠금으로 사용하지 않는다.
 * 접속 상태는 화면이 활성화된 동안만 수집하고 입력 내용은 공유하지 않는다. */
sealed interface ShoppingPresenceUiState {
    data object NotConnected : ShoppingPresenceUiState
    data object Connecting : ShoppingPresenceUiState
    data object Reconnecting : ShoppingPresenceUiState
    data object Unavailable : ShoppingPresenceUiState
    data class Connected(
        val viewers: List<ShoppingCollaboratorUiModel> = emptyList(),
        val editing: Map<String, List<ShoppingCollaboratorUiModel>> = emptyMap(),
        val recentChanges: Map<String, ShoppingCollaboratorUiModel> = emptyMap(),
    ) : ShoppingPresenceUiState
}

data class ShoppingCollaboratorUiModel(val userId: String, val displayName: String,
    val emoji: com.woorisseum.core.domain.household.ProfileEmoji = com.woorisseum.core.domain.household.ProfileEmoji.Cat,
    val field: com.woorisseum.core.domain.shopping.ShoppingEditingField? = null)

internal fun com.woorisseum.core.domain.shopping.ShoppingPresence.toUi(): ShoppingPresenceUiState = when (connection) {
    com.woorisseum.core.domain.shopping.ShoppingPresenceConnection.Connecting -> ShoppingPresenceUiState.Connecting
    com.woorisseum.core.domain.shopping.ShoppingPresenceConnection.Reconnecting -> ShoppingPresenceUiState.Reconnecting
    com.woorisseum.core.domain.shopping.ShoppingPresenceConnection.Unavailable -> ShoppingPresenceUiState.Unavailable
    com.woorisseum.core.domain.shopping.ShoppingPresenceConnection.Live -> ShoppingPresenceUiState.Connected(
        viewers = participants.map { ShoppingCollaboratorUiModel(it.profile.userId, it.profile.name, it.profile.emoji) },
        editing = participants.filter { it.target != null }.groupBy { it.target!!.itemId }.mapValues { (_, people) ->
            people.map { ShoppingCollaboratorUiModel(it.profile.userId, it.profile.name, it.profile.emoji, it.target?.field) }
        })
}
