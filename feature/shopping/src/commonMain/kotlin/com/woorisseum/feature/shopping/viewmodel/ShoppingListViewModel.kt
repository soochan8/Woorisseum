package com.woorisseum.feature.shopping.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.woorisseum.core.domain.common.ShoppingFailure
import com.woorisseum.core.domain.common.RemoteFailure
import com.woorisseum.core.domain.common.AppError
import com.woorisseum.core.domain.common.AppResult
import com.woorisseum.core.domain.shopping.*
import com.woorisseum.feature.shopping.model.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 목록의 원본은 Repository가 소유하고 ViewModel은 입력·관찰·저장 결과만 관리한다. */
class ShoppingListViewModel(private val repository: ShoppingRepository, private val presenceRepository: ShoppingPresenceRepository) : ViewModel() {
    private val _uiState = MutableStateFlow(ShoppingListUiState(isLoading = true))
    val uiState = _uiState.asStateFlow()
    private val visibleScreens = mutableSetOf<String>()
    private val presenceScreens = mutableSetOf<String>()
    private val historyScreens = mutableSetOf<String>()
    private var historyJob: Job? = null
    private var historyVersion: Triple<ShoppingScope, Long, Long>? = null
    private var defaults: List<ShoppingCategoryDefinition>? = null
    private var observation: Job? = null
    private var pendingCompletion: ((ShoppingListUiState) -> ShoppingListUiState)? = null
    private var historyDeleteRequest: String? = null
    private var pendingMove: ShoppingListUiIntent.MoveCategory? = null

    private val visible = MutableStateFlow(false)

    init { observePresence() }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observePresence() {
        val target = _uiState.map { state -> state.editor?.let { ShoppingEditingTarget(it.original.id, it.focusedField) } }
            .distinctUntilChanged().stateIn(viewModelScope, SharingStarted.Eagerly, null)
        viewModelScope.launch {
            combine(visible, _uiState.map { it.scope }.distinctUntilChanged()) { shown, scope ->
                if (shown) scope as? ShoppingScope.Shared else null
            }.distinctUntilChanged().flatMapLatest { scope ->
                if (scope == null) flowOf(ShoppingPresenceUiState.NotConnected)
                else presenceRepository.observe(scope, target).map { it.toUi() }
            }.collect { presence -> _uiState.update { it.copy(presence = presence) } }
        }
    }

    fun onIntent(intent: ShoppingListUiIntent) {
        when (intent) {
            is ShoppingListUiIntent.RequestDeleteHistory -> {
                val state = _uiState.value
                if (state.canWrite) {
                    val trip = state.trips.firstOrNull { it.id == intent.tripId } ?: return
                    historyDeleteRequest = kotlin.uuid.Uuid.random().toString()
                    _uiState.update { it.copy(historyToDelete = trip, operationError = null) }
                }
                return
            }
            ShoppingListUiIntent.CancelDeleteHistory -> {
                if (!_uiState.value.isSaving) _uiState.update { it.copy(historyToDelete = null) }
                return
            }
            ShoppingListUiIntent.ConfirmDeleteHistory -> {
                val state = _uiState.value
                val trip = state.historyToDelete ?: return
                val request = historyDeleteRequest ?: return
                if (state.operationError == ShoppingStorageError.CONFLICT) return
                write({ repository.deleteTrip(state.scope, trip.id, trip.revision, trip.receiptRevision, request) }) {
                    it.copy(historyToDelete = null, trips = it.trips.filterNot { row -> row.id == trip.id })
                }
                return
            }

            is ShoppingListUiIntent.ScreenVisible -> {
                visibleScreens.add(intent.lease)
                if (intent.showPresence) presenceScreens.add(intent.lease)
                visible.value = presenceScreens.isNotEmpty()
                if (defaults != null && !_uiState.value.isSaving && observation?.isActive != true) observe()
                return
            }
            is ShoppingListUiIntent.ScreenHidden -> {
                visibleScreens.remove(intent.lease)
                presenceScreens.remove(intent.lease)
                visible.value = presenceScreens.isNotEmpty()
                if (visibleScreens.isEmpty()) {
                    visible.value = false
                    _uiState.update { it.copy(editor = it.editor?.copy(focusedField = null)) }
                    observation?.cancel()
                    _uiState.update { it.copy(isLoading = false) }
                }
                return
            }
            is ShoppingListUiIntent.HistoryEntered -> {
                historyScreens.add(intent.lease)
                if (historyVersion != Triple(_uiState.value.scope, _uiState.value.tripCount, _uiState.value.historyRevision) || _uiState.value.historyError != null) loadHistory(reset = true)
                return
            }
            is ShoppingListUiIntent.HistoryExited -> {
                historyScreens.remove(intent.lease)
                if (historyScreens.isEmpty()) {
                    historyJob?.cancel()
                    _uiState.update { it.copy(historyLoading = false) }
                }
                return
            }
            ShoppingListUiIntent.RefreshHistory -> { loadHistory(reset = true); return }
            ShoppingListUiIntent.LoadMoreHistory -> { if (_uiState.value.historyNext != null) loadHistory(reset = false); return }
            ShoppingListUiIntent.RetryHistory -> {
                if (_uiState.value.loadError != null) observe() else loadHistory(reset = true)
                return
            }
            ShoppingListUiIntent.ConfirmFinish -> {
                val state = _uiState.value
                val ids = state.finishItemIds ?: return
                if (state.canFinish && ids.isNotEmpty()) write({ repository.finishShopping(ids, state.scope) }) { it.copy(finishItemIds = null) }
                return
            }
            is ShoppingListUiIntent.InitializeCategories -> {
                _uiState.update { it.copy(reservedCategoryNames = intent.reservedNames.toSet()) }
                if (defaults == null) { defaults = intent.categories.toList(); if (visibleScreens.isNotEmpty()) observe() }
                return
            }
            ShoppingListUiIntent.Retry -> { if (!_uiState.value.isSaving && !_uiState.value.isLoading) observe(); return }
            ShoppingListUiIntent.ReloadEditor -> { if (!_uiState.value.isSaving) observe(_uiState.value.editor?.original?.id); return }
            ShoppingListUiIntent.AddItem -> { addItem(); return }
            ShoppingListUiIntent.SubmitEdit -> { editItem(); return }
            ShoppingListUiIntent.SubmitCategory -> { saveCategory(); return }
            ShoppingListUiIntent.ConfirmDeleteCategory -> {
                val state = _uiState.value
                val category = state.categories.find { it.category == state.categoryToDelete } ?: return
                val revision = state.deleteCategoryRevision ?: return
                val count = state.deleteCategoryUsage ?: return
                write({ repository.deleteCategory(category.category, revision, count, state.scope) }) {
                    it.copy(categoryToDelete = null, categoryEditor = null)
                }
                return
            }
            is ShoppingListUiIntent.MoveCategory -> {
                if (_uiState.value.categoryEditor == null && _uiState.value.categoryToDelete == null) {
                    if (_uiState.value.isSaving) pendingMove = intent
                    else write({ repository.moveCategory(intent.category, intent.before, _uiState.value.scope) }) { it }
                }
                return
            }
            is ShoppingListUiIntent.SetPurchased -> {
                val state = _uiState.value
                val item = state.items.find { it.id == intent.itemId } ?: return
                write({ repository.setPurchased(intent.itemId, intent.purchased, item.purchaseRevision, state.scope) }) { it }; return
            }
            is ShoppingListUiIntent.DeleteItem -> {
                val state = _uiState.value
                val item = state.items.find { it.id == intent.itemId } ?: return
                write({ repository.deleteItem(intent.itemId, item.rowRevision, state.scope) }) {
                    it.copy(editor = it.editor?.takeUnless { draft -> draft.original.id == intent.itemId })
                }
                return
            }
            else -> Unit
        }
        if (_uiState.value.operationError == ShoppingStorageError.PENDING_WRITE || _uiState.value.loadError == ShoppingStorageError.PENDING_WRITE) {
            _uiState.update { state -> when (intent) {
                ShoppingListUiIntent.CancelEdit -> state.copy(editor = null)
                ShoppingListUiIntent.CancelFinish -> state.copy(finishItemIds = null)
                ShoppingListUiIntent.CancelCategoryEdit -> state.copy(categoryEditor = null)
                ShoppingListUiIntent.CancelDeleteCategory -> state.copy(categoryToDelete = null)
                ShoppingListUiIntent.CloseCategoryManagement -> state.copy(categoryEditor = null, categoryToDelete = null)
                else -> state
            } }
            return
        }
        _uiState.update { state ->
            // 저장 중 초안 변경·닫기를 막아 성공 응답이 새로운 입력을 지우지 않게 한다.
            if (state.isSaving) return@update state
            when (intent) {
                ShoppingListUiIntent.DismissStorageError -> state.copy(operationError = null)
                ShoppingListUiIntent.ReloadEditor -> state.editor?.original?.id?.let { state.openEditor(it) } ?: state
                is ShoppingListUiIntent.OpenCategoryEditor -> {
                    val category = intent.category?.let { id -> state.categories.find { it.category == id } }
                    if (!state.canWrite || (intent.category != null && category == null)) state
                    else state.copy(categoryEditor = ShoppingCategoryEditorUiState(category), categoryToDelete = null, operationError = null)
                }
                is ShoppingListUiIntent.CategoryNameChanged -> state.copy(categoryEditor = state.categoryEditor?.copy(nameInput = intent.value, error = null))
                ShoppingListUiIntent.CancelCategoryEdit -> state.copy(categoryEditor = null, operationError = null)
                is ShoppingListUiIntent.RequestDeleteCategory -> if (!state.canWrite || state.categories.none { it.category == intent.category }) state else
                    state.copy(categoryToDelete = intent.category, categoryEditor = null, operationError = null,
                        deleteCategoryRevision = state.categories.single { it.category == intent.category }.revision,
                        deleteCategoryUsage = state.categoryUsage[intent.category] ?: 0)
                ShoppingListUiIntent.CancelDeleteCategory -> state.copy(categoryToDelete = null, operationError = null)
                ShoppingListUiIntent.CloseCategoryManagement -> state.copy(categoryEditor = null, categoryToDelete = null, operationError = null)
                // 확인 시점의 ID만 고정하고, 실제 구매 상태는 저장소가 트랜잭션 안에서 다시 확인한다.
                ShoppingListUiIntent.RequestFinish -> if (state.canFinish && state.canWrite && state.totalPurchasedCount > 0)
                    state.copy(finishItemIds = state.items.filter { it.purchased }.map { it.id }.toSet(), operationError = null) else state
                ShoppingListUiIntent.CancelFinish -> state.copy(finishItemIds = null)
                is ShoppingListUiIntent.QuickNameChanged -> state.copy(quickNameInput = intent.value, quickNameError = null, duplicateItemId = null)
                is ShoppingListUiIntent.QuickCategoryChanged -> if (state.acceptsCategory(intent.category)) state.copy(quickCategory = intent.category) else state
                is ShoppingListUiIntent.CategoryFilterChanged -> if (intent.filter !is ShoppingCategoryFilter.Category || state.acceptsCategory(intent.filter.value)) state.copy(categoryFilter = intent.filter) else state
                is ShoppingListUiIntent.EditCategory -> if (state.acceptsCategory(intent.category)) state.copy(editor = state.editor?.copy(category = intent.category)) else state
                ShoppingListUiIntent.OpenDuplicateItem -> state.duplicateItemId?.let { state.openEditor(it) } ?: state
                is ShoppingListUiIntent.OpenEditor -> state.openEditor(intent.itemId)
                ShoppingListUiIntent.TogglePurchasedSection -> state.copy(purchasedExpanded = !state.purchasedExpanded)
                is ShoppingListUiIntent.EditName -> state.copy(editor = state.editor?.copy(nameInput = intent.value, nameError = null))
                is ShoppingListUiIntent.EditQuantity -> state.copy(editor = state.editor?.copy(quantityInput = intent.value))
                is ShoppingListUiIntent.EditMemo -> state.copy(editor = state.editor?.copy(memoInput = intent.value))
                is ShoppingListUiIntent.EditorFocusChanged -> state.copy(editor = state.editor?.let { editor ->
                    if (editor.original.id != intent.itemId) editor
                    else if (intent.focused) editor.copy(focusedField = intent.field)
                    else if (editor.focusedField == intent.field) editor.copy(focusedField = null) else editor
                })
                ShoppingListUiIntent.CancelEdit -> state.copy(editor = null, operationError = null)
            }
        }
    }

    private fun observe(reloadEditorId: String? = null) {
        val initial = defaults ?: return
        observation?.cancel()
        _uiState.update { it.copy(isLoading = true, loadError = null) }
        observation = viewModelScope.launch {
            var backoff = 1_000L
            while (true) {
                when (val initialized = repository.initializeCategories(initial)) {
                    is AppResult.Failure -> {
                        if (initialized.error == AppError.Shopping(ShoppingFailure.SavedRefreshFailed)) {
                            val complete = pendingCompletion
                            pendingCompletion = null
                            if (complete != null) _uiState.update { complete(it).copy(operationError = null) }
                        }
                        if (initialized.error !is AppError.Remote && initialized.error != AppError.Storage &&
                            initialized.error != AppError.Shopping(ShoppingFailure.PendingWrite) &&
                            initialized.error != AppError.Shopping(ShoppingFailure.ScopeChanged) &&
                            initialized.error != AppError.Shopping(ShoppingFailure.SavedRefreshFailed)) {
                            pendingCompletion = null
                            _uiState.update { it.copy(operationError = initialized.error.toUi()) }
                        }
                        _uiState.update { it.copy(isLoading = false, loadError = initialized.error.toUi(),
                        finishItemIds = if (initialized.error == AppError.Shopping(ShoppingFailure.NothingToFinish)) null else it.finishItemIds) }
                        val retryable = (initialized.error as? AppError.Remote)?.reason in setOf(RemoteFailure.Network, RemoteFailure.Unavailable, RemoteFailure.RateLimited) ||
                            initialized.error == AppError.Shopping(ShoppingFailure.SavedRefreshFailed)
                        if (retryable && visibleScreens.isNotEmpty()) {
                            delay(backoff)
                            backoff = (backoff * 2).coerceAtMost(30_000)
                            _uiState.update { it.copy(isLoading = true) }
                            continue
                        }
                        return@launch
                    }
                    is AppResult.Success -> {
                        val complete = pendingCompletion
                        pendingCompletion = null
                        if (complete != null) _uiState.update { complete(it).copy(operationError = null) }
                    }
                }
                break
            }
            var reload = reloadEditorId
            repository.observeList().collect { result ->
                _uiState.update { state -> when (result) {
                    is AppResult.Success -> state.withList(result.data).let { current -> reload?.let(current::openEditor) ?: current }
                    is AppResult.Failure -> state.copy(isLoading = false, loadError = result.error.toUi())
                } }
                if (result is AppResult.Success) {
                    reload = null
                    val state = _uiState.value
                    if (historyScreens.isNotEmpty() && state.canFinish && historyVersion != Triple(state.scope, state.tripCount, state.historyRevision)) loadHistory(reset = true)
                }
            }
        }
    }

    private fun loadHistory(reset: Boolean) {
        val state = _uiState.value
        if (historyScreens.isEmpty() || !state.canFinish || (!reset && historyJob?.isActive == true)) return
        val scope = state.scope
        val before = if (reset) null else state.historyNext ?: return
        historyVersion = Triple(scope, state.tripCount, state.historyRevision)
        historyJob?.cancel()
        _uiState.update { it.copy(historyLoading = true, historyError = null) }
        val target = if (reset) maxOf(20, state.trips.size) else 20
        historyJob = viewModelScope.launch {
            val collected = mutableListOf<ShoppingTrip>()
            var cursor = before
            do {
                when (val result = repository.loadHistory(scope, cursor)) {
                    is AppResult.Failure -> {
                        if (_uiState.value.scope == scope) _uiState.update { it.copy(historyLoading = false, historyError = result.error.toUi()) }
                        return@launch
                    }
                    is AppResult.Success -> {
                        collected.addAll(result.data.trips)
                        cursor = result.data.next
                    }
                }
            } while (reset && collected.size < target && cursor != null)
            if (_uiState.value.scope == scope) _uiState.update {
                it.copy(trips = if (reset) collected else (it.trips + collected).distinctBy { trip -> trip.id },
                    historyNext = cursor, historyLoading = false, historyError = null)
            }
        }
    }

    private fun addItem() {
        val state = _uiState.value
        if (!state.canWrite) return
        val name = ShoppingText.normalize(state.quickNameInput)
        if (!ShoppingText.valid(name, required = true) && name.isNotEmpty()) {
            _uiState.update { it.copy(quickNameError = ShoppingNameError.TOO_LONG) }; return
        }
        val duplicate = findDuplicateShoppingItem(state.items, name)
        if (name.isEmpty() || duplicate != null) {
            _uiState.update { it.copy(quickNameError = if (name.isEmpty()) ShoppingNameError.REQUIRED else ShoppingNameError.DUPLICATE,
                duplicateItemId = duplicate?.id) }; return
        }
        val input = ShoppingItemInput(name = name, category = state.quickCategory)
        write({ repository.addItem(input, state.scope) }) {
            it.copy(quickNameInput = "", quickNameError = null, duplicateItemId = null,
                categoryFilter = when (val filter = it.categoryFilter) {
                    ShoppingCategoryFilter.All -> filter
                    ShoppingCategoryFilter.Uncategorized -> if (input.category == null) filter else ShoppingCategoryFilter.All
                    is ShoppingCategoryFilter.Category -> if (input.category == filter.value) filter else ShoppingCategoryFilter.All
                })
        }
    }

    private fun editItem() {
        val state = _uiState.value
        val draft = state.editor ?: return
        if (!state.canWrite) return
        val name = ShoppingText.normalize(draft.nameInput)
        if (!ShoppingText.valid(name, true) || !ShoppingText.valid(draft.quantityInput) || !ShoppingText.valid(draft.memoInput)) {
            _uiState.update { it.copy(operationError = ShoppingStorageError.INVALID_INPUT) }; return
        }
        if (name.isEmpty() || findDuplicateShoppingItem(state.items, name, draft.original.id) != null) {
            _uiState.update { it.copy(editor = draft.copy(nameError = if (name.isEmpty()) ShoppingNameError.REQUIRED else ShoppingNameError.DUPLICATE)) }; return
        }
        write({ repository.updateItem(draft.original.id, ShoppingItemInput(name, draft.quantityInput,
            draft.memoInput, draft.category), draft.original.revision, state.scope) }) { it.copy(editor = null) }
    }

    private fun saveCategory() {
        val state = _uiState.value
        val draft = state.categoryEditor ?: return
        if (!state.canWrite) return
        val error = validateShoppingCategoryName(draft.nameInput, state.categories, draft.original?.category, state.reservedCategoryNames)
        if (error != null) { _uiState.update { it.copy(categoryEditor = draft.copy(error = error)) }; return }
        write({ draft.original?.let { repository.renameCategory(it.category, draft.nameInput, it.revision, state.scope) }
            ?: repository.addCategory(draft.nameInput, state.scope) }) { it.copy(categoryEditor = null) }
    }

    /** 성공 전 목록을 직접 변경하지 않는다. 실패 시 초안을 유지하고 재시도를 사용자에게 맡긴다. */
    private fun write(operation: suspend () -> AppResult<Unit>, onSuccess: (ShoppingListUiState) -> ShoppingListUiState) {
        if (!_uiState.value.canWrite) return
        _uiState.update { it.copy(isSaving = true, operationError = null) }
        viewModelScope.launch {
            try {
                when (val result = operation()) {
                    is AppResult.Success -> _uiState.update { onSuccess(it).copy(isSaving = false) }
                    is AppResult.Failure -> {
                        if (result.error == AppError.Shopping(ShoppingFailure.PendingWrite)) pendingCompletion = onSuccess
                        _uiState.update { it.copy(isSaving = false, operationError = result.error.toUi(),
                            finishItemIds = if (result.error == AppError.Shopping(ShoppingFailure.NothingToFinish)) null else it.finishItemIds,
                            categoryToDelete = if (result.error == AppError.Shopping(ShoppingFailure.CategoryUsageChanged) || result.error == AppError.Conflict) null else it.categoryToDelete) }
                    }
                }
            } finally {
                _uiState.update { it.copy(isSaving = false) }
                val move = pendingMove
                pendingMove = null
                if (move != null) onIntent(move)
                if (visibleScreens.isNotEmpty() && !_uiState.value.isSaving && observation?.isActive != true) observe()
            }
        }
    }
}

/** 조회 갱신은 입력 초안을 보존하고 사라진 참조·필터만 정리한다. */
private fun ShoppingListUiState.withList(list: ShoppingList): ShoppingListUiState {
    if (scope != list.scope) return copy(items = list.items, categories = list.categories, scope = list.scope, connection = list.connection,
        scopeChanged = true, historyToDelete = null, canFinish = list.canFinish, tripCount = list.tripCount, historyRevision = list.historyRevision, trips = emptyList(), historyNext = null,
        historyError = null, historyLoading = false, categoriesInitialized = true, isLoading = false, loadError = null, operationError = null,
        quickNameInput = "", quickNameError = null, quickCategory = null, categoryFilter = ShoppingCategoryFilter.All,
        editor = null, categoryEditor = null, categoryToDelete = null, deleteCategoryRevision = null, deleteCategoryUsage = null, duplicateItemId = null)
    val ids = list.categories.map { it.category }.toSet()
    val itemIds = list.items.map { it.id }.toSet()
    val deletionChanged = !isSaving && operationError != ShoppingStorageError.PENDING_WRITE && categoryToDelete != null &&
        ((list.items.count { it.category == categoryToDelete } != deleteCategoryUsage) ||
            list.categories.find { it.category == categoryToDelete }?.revision != deleteCategoryRevision)
    return copy(items = list.items, categories = list.categories, connection = list.connection, canFinish = list.canFinish, tripCount = list.tripCount, historyRevision = list.historyRevision,
        operationError = if (deletionChanged) ShoppingStorageError.CATEGORY_USAGE_CHANGED else operationError, categoriesInitialized = true, isLoading = false, loadError = null,
        quickCategory = quickCategory?.takeIf { it in ids },
        categoryFilter = if ((categoryFilter as? ShoppingCategoryFilter.Category)?.value?.let { it !in ids } == true) ShoppingCategoryFilter.All else categoryFilter,
        editor = editor?.takeIf { it.original.id in itemIds }?.let { draft ->
            draft.copy(category = draft.category?.takeIf { it in ids })
        },
        categoryEditor = categoryEditor?.takeIf { it.original == null || it.original.category in ids },
        categoryToDelete = categoryToDelete?.takeIf { it in ids && !deletionChanged },
        duplicateItemId = duplicateItemId?.takeIf { it in itemIds },
        quickNameError = if (duplicateItemId != null && duplicateItemId !in itemIds) null else quickNameError)
}
private fun ShoppingListUiState.openEditor(id: String): ShoppingListUiState {
    val item = items.find { it.id == id } ?: return this
    return copy(editor = ShoppingItemEditorUiState(item), quickNameError = null, duplicateItemId = null, operationError = null,
        purchasedExpanded = purchasedExpanded || item.purchased,
        categoryFilter = if (categoryFilter.matches(item)) categoryFilter else ShoppingCategoryFilter.All)
}
internal fun AppError.toUi() = when (this) {
    is AppError.Finance -> ShoppingStorageError.STORAGE
    is AppError.Invitation -> ShoppingStorageError.STORAGE
    is AppError.Remote -> when (reason) {
        RemoteFailure.Network -> ShoppingStorageError.NETWORK
        RemoteFailure.Authentication -> ShoppingStorageError.AUTHENTICATION
        RemoteFailure.Permission -> ShoppingStorageError.PERMISSION
        RemoteFailure.RateLimited -> ShoppingStorageError.RATE_LIMITED
        RemoteFailure.Unavailable -> ShoppingStorageError.UNAVAILABLE
        RemoteFailure.InvalidResponse -> ShoppingStorageError.INVALID_RESPONSE
        RemoteFailure.Configuration -> ShoppingStorageError.CONFIGURATION
    }
    is AppError.Shopping -> when (reason) {
        ShoppingFailure.NothingToFinish -> ShoppingStorageError.NOTHING_TO_FINISH
        ShoppingFailure.ScopeChanged -> ShoppingStorageError.SCOPE_CHANGED
        ShoppingFailure.CategoryUsageChanged -> ShoppingStorageError.CATEGORY_USAGE_CHANGED
        ShoppingFailure.PendingWrite -> ShoppingStorageError.PENDING_WRITE
        ShoppingFailure.SavedRefreshFailed -> ShoppingStorageError.SAVED_REFRESH_FAILED
        ShoppingFailure.DuplicateName -> ShoppingStorageError.DUPLICATE_NAME
        ShoppingFailure.InitializationRequired, ShoppingFailure.InitializationConflict -> ShoppingStorageError.INITIALIZATION
    }
    AppError.Storage -> ShoppingStorageError.STORAGE
    AppError.NotFound -> ShoppingStorageError.NOT_FOUND
    AppError.Conflict -> ShoppingStorageError.CONFLICT
    AppError.InvalidInput -> ShoppingStorageError.INVALID_INPUT
}
