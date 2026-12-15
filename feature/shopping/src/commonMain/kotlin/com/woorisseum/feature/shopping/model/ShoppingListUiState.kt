package com.woorisseum.feature.shopping.model

import com.woorisseum.core.domain.shopping.ShoppingScope
import com.woorisseum.core.domain.shopping.ShoppingTrip
import com.woorisseum.core.domain.shopping.ShoppingItem
import com.woorisseum.core.domain.shopping.ShoppingCategory
import com.woorisseum.core.domain.shopping.ShoppingCategoryDefinition
import com.woorisseum.core.domain.shopping.ShoppingCategoryNameError

/** DB 목록과 입력 초안을 구분한다. 로컬 저장은 기기 간 공유를 의미하지 않는다. */
data class ShoppingListUiState(
    val items: List<ShoppingItem> = emptyList(),
    val scope: ShoppingScope = ShoppingScope.Personal,
    val connection: com.woorisseum.core.domain.shopping.ShoppingConnection = com.woorisseum.core.domain.shopping.ShoppingConnection.NotShared,
    val scopeChanged: Boolean = false,
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    val loadError: ShoppingStorageError? = null,
    val operationError: ShoppingStorageError? = null,
    val canFinish: Boolean = false,
    val categories: List<ShoppingCategoryDefinition> = emptyList(),
    val categoriesInitialized: Boolean = false,
    val reservedCategoryNames: Set<String> = emptySet(),
    val categoryEditor: ShoppingCategoryEditorUiState? = null,
    val categoryToDelete: ShoppingCategory? = null,
    val deleteCategoryRevision: Long? = null,
    val deleteCategoryUsage: Int? = null,
    val trips: List<ShoppingTrip> = emptyList(),
    val tripCount: Long = 0,
    val historyToDelete: ShoppingTrip? = null,
    val historyRevision: Long = 0,
    val historyNext: com.woorisseum.core.domain.shopping.ShoppingHistoryCursor? = null,
    val historyLoading: Boolean = false,
    val historyError: ShoppingStorageError? = null,
    val finishItemIds: Set<String>? = null,
    val quickNameInput: String = "",
    val quickCategory: ShoppingCategory? = null,
    val categoryFilter: ShoppingCategoryFilter = ShoppingCategoryFilter.All,
    val quickNameError: ShoppingNameError? = null,
    val duplicateItemId: String? = null,
    val purchasedExpanded: Boolean = false,
    val editor: ShoppingItemEditorUiState? = null,
    val presence: ShoppingPresenceUiState = ShoppingPresenceUiState.NotConnected,
) {
    val canWrite: Boolean get() = categoriesInitialized && !isLoading && loadError == null && !isSaving && operationError != ShoppingStorageError.PENDING_WRITE
    val categoryUsage: Map<ShoppingCategory?, Int> get() = items.groupingBy { it.category }.eachCount()
    val totalPurchasedCount: Int get() = items.count { it.purchased }
    val itemsToFinish: List<ShoppingItem> get() = items.filter { it.purchased && it.id in finishItemIds.orEmpty() }
    // 화면 그룹을 위한 투영이다. 원본 목록을 따로 복제해 보관하지 않는다.
    val currentEditedItem: ShoppingItem? get() = editor?.original?.id?.let { id -> items.firstOrNull { it.id == id } }
    val pendingItems: List<ShoppingItem> get() = items.filter { !it.purchased && categoryFilter.matches(it) }
    val purchasedItems: List<ShoppingItem> get() = items.filter { it.purchased && categoryFilter.matches(it) }
}

data class ShoppingItemEditorUiState(
    val original: ShoppingItem,
    val nameInput: String = original.name,
    val focusedField: com.woorisseum.core.domain.shopping.ShoppingEditingField? = null,
    val quantityInput: String = original.quantity.orEmpty(),
    val memoInput: String = original.memo.orEmpty(),
    val nameError: ShoppingNameError? = null,
    val category: ShoppingCategory? = original.category,
) {
    val hasChanges: Boolean get() = nameInput.trim() != original.name ||
        quantityInput.normalizedShoppingText() != original.quantity.normalizedShoppingText() ||
        memoInput.normalizedShoppingText() != original.memo.normalizedShoppingText() || category != original.category
}

enum class ShoppingNameError { REQUIRED, DUPLICATE, TOO_LONG }

data class ShoppingCategoryEditorUiState(
    val original: ShoppingCategoryDefinition? = null,
    val nameInput: String = original?.name.orEmpty(),
    val error: ShoppingCategoryNameError? = null,
) {
    val hasChanges: Boolean get() = original == null || nameInput.trim() != original.name
}

enum class ShoppingStorageError { STORAGE, NOT_FOUND, CONFLICT, INVALID_INPUT, NETWORK, AUTHENTICATION, PERMISSION, RATE_LIMITED,
    UNAVAILABLE, INVALID_RESPONSE, CONFIGURATION, SCOPE_CHANGED, CATEGORY_USAGE_CHANGED,
    PENDING_WRITE, SAVED_REFRESH_FAILED, DUPLICATE_NAME, INITIALIZATION, NOTHING_TO_FINISH }

sealed interface ShoppingListUiIntent {
    data class RequestDeleteHistory(val tripId: String) : ShoppingListUiIntent
    data object CancelDeleteHistory : ShoppingListUiIntent
    data object ConfirmDeleteHistory : ShoppingListUiIntent
    data class ScreenVisible(val lease: String, val showPresence: Boolean = true) : ShoppingListUiIntent
    data class ScreenHidden(val lease: String) : ShoppingListUiIntent
    data class HistoryEntered(val lease: String) : ShoppingListUiIntent
    data class HistoryExited(val lease: String) : ShoppingListUiIntent
    data object RefreshHistory : ShoppingListUiIntent
    data object LoadMoreHistory : ShoppingListUiIntent
    data object RetryHistory : ShoppingListUiIntent
    data object Retry : ShoppingListUiIntent
    data object DismissStorageError : ShoppingListUiIntent
    data object ReloadEditor : ShoppingListUiIntent
    data class InitializeCategories(val categories: List<ShoppingCategoryDefinition>, val reservedNames: Set<String>) : ShoppingListUiIntent
    data class MoveCategory(val category: ShoppingCategory, val before: ShoppingCategory?) : ShoppingListUiIntent
    data class OpenCategoryEditor(val category: ShoppingCategory? = null) : ShoppingListUiIntent
    data class CategoryNameChanged(val value: String) : ShoppingListUiIntent
    data object SubmitCategory : ShoppingListUiIntent
    data object CancelCategoryEdit : ShoppingListUiIntent
    data class RequestDeleteCategory(val category: ShoppingCategory) : ShoppingListUiIntent
    data object CancelDeleteCategory : ShoppingListUiIntent
    data object ConfirmDeleteCategory : ShoppingListUiIntent
    data object CloseCategoryManagement : ShoppingListUiIntent
    data object RequestFinish : ShoppingListUiIntent
    data object CancelFinish : ShoppingListUiIntent
    data object ConfirmFinish : ShoppingListUiIntent
    data class QuickNameChanged(val value: String) : ShoppingListUiIntent
    data class QuickCategoryChanged(val category: ShoppingCategory?) : ShoppingListUiIntent
    data class CategoryFilterChanged(val filter: ShoppingCategoryFilter) : ShoppingListUiIntent
    data class EditCategory(val category: ShoppingCategory?) : ShoppingListUiIntent
    data object AddItem : ShoppingListUiIntent
    data object OpenDuplicateItem : ShoppingListUiIntent
    data class SetPurchased(val itemId: String, val purchased: Boolean) : ShoppingListUiIntent
    data object TogglePurchasedSection : ShoppingListUiIntent
    data class OpenEditor(val itemId: String) : ShoppingListUiIntent
    data class EditorFocusChanged(val itemId: String, val field: com.woorisseum.core.domain.shopping.ShoppingEditingField, val focused: Boolean) : ShoppingListUiIntent
    data class EditName(val value: String) : ShoppingListUiIntent
    data class EditQuantity(val value: String) : ShoppingListUiIntent
    data class EditMemo(val value: String) : ShoppingListUiIntent
    data object SubmitEdit : ShoppingListUiIntent
    data object CancelEdit : ShoppingListUiIntent
    data class DeleteItem(val itemId: String) : ShoppingListUiIntent
}

/** 선택 입력의 빈 값과 앞뒤 공백을 비교·적용 경계에서 동일하게 처리한다. */
internal fun String?.normalizedShoppingText(): String? = this?.trim()?.takeIf { it.isNotEmpty() }

/** 전체·미분류·지정 분류를 구분하며 원본 목록은 유지한다. */
sealed interface ShoppingCategoryFilter {
    data object All : ShoppingCategoryFilter
    data object Uncategorized : ShoppingCategoryFilter
    data class Category(val value: ShoppingCategory) : ShoppingCategoryFilter

    fun matches(item: ShoppingItem): Boolean = when (this) {
        All -> true
        Uncategorized -> item.category == null
        is Category -> item.category == value
    }
}
