package com.woorisseum.feature.shopping.model

import com.woorisseum.core.domain.shopping.ShoppingTrip

data class ShoppingTripDetailUiState(
    val trip: ShoppingTrip? = null,
    val loading: Boolean = false,
    val ready: Boolean = false,
    val error: ShoppingStorageError? = null,
    val editor: ShoppingTripTitleDraft? = null,
)

data class ShoppingTripTitleDraft(
    val text: String,
    val revision: Long,
    val saving: Boolean = false,
    val error: ShoppingStorageError? = null,
    val visible: Boolean = true,
)

sealed interface ShoppingTripDetailUiIntent {
    data object Retry : ShoppingTripDetailUiIntent
    data object OpenTitle : ShoppingTripDetailUiIntent
    data object CloseTitle : ShoppingTripDetailUiIntent
    data class ChangeTitle(val value: String) : ShoppingTripDetailUiIntent
    data object SaveTitle : ShoppingTripDetailUiIntent
    data object ReloadTitle : ShoppingTripDetailUiIntent
}
