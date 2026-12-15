package com.woorisseum.core.data.shopping

import com.woorisseum.core.domain.common.*
import com.woorisseum.core.domain.household.HouseholdRepository
import com.woorisseum.core.domain.shopping.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import com.woorisseum.core.domain.shopping.receipt.*
import com.woorisseum.core.data.shopping.receipt.*
import kotlin.uuid.Uuid

/** 저장 범위 선택과 쓰기 수명을 담당한다. 로컬 기록을 서버 목록으로 자동 이관하지 않는다. */
internal class DefaultShoppingRepository(
    private val local: LocalShoppingRepository,
    private val household: HouseholdRepository,
    private val remote: SupabaseShoppingDataSource?,
) : ShoppingRepository {
    private val mutex = Mutex()
    private val selected = MutableStateFlow<ShoppingScope?>(null)
    private var realtimeConnection = ShoppingConnection.Connecting
    private val serverList = MutableStateFlow<AppResult<ShoppingList>?>(null)
    // 디스크 outbox는 후속 범위다. 현재 프로세스의 불확실한 쓰기만 그대로 재시도한다.
    private var pending: ShoppingCommand? = null

    override suspend fun initializeCategories(defaults: List<ShoppingCategoryDefinition>): AppResult<Unit> = mutex.withLock {
        val scope = when (val resolved = resolveScope()) {
            is AppResult.Failure -> return@withLock resolved
            is AppResult.Success -> resolved.data
        }
        var resolvedWrite = false
        pending?.let { command ->
            if (scope != command.scope) return@withLock scopeChanged()
            when (val result = send(command)) {
                is AppResult.Failure -> return@withLock result
                is AppResult.Success -> resolvedWrite = true
            }
        }
        if (scope == ShoppingScope.Personal) {
            when (val result = local.initializeCategories(defaults)) {
                is AppResult.Failure -> result
                is AppResult.Success -> { selected.value = scope; result }
            }
        } else {
            scope as ShoppingScope.Shared
            val data = remote ?: return@withLock scopeChanged()
            var snapshot = when (val result = data.load(scope)) {
                is AppResult.Failure -> return@withLock if (resolvedWrite) AppResult.Failure(AppError.Shopping(ShoppingFailure.SavedRefreshFailed)) else result
                is AppResult.Success -> result.data
            }
            if (!snapshot.initialized) {
                val command = command(scope, ShoppingOperation.INITIALIZE, buildJsonObject {
                    put("p_category_names", JsonArray(defaults.map { JsonPrimitive(it.name) }))
                })
                when (val result = send(command)) {
                    is AppResult.Failure -> return@withLock result
                    is AppResult.Success -> Unit
                }
                snapshot = when (val result = data.load(scope)) {
                    is AppResult.Failure -> return@withLock AppResult.Failure(AppError.Shopping(ShoppingFailure.SavedRefreshFailed))
                    is AppResult.Success -> result.data
                }
            }
            if (!snapshot.initialized) return@withLock AppResult.Failure(AppError.Remote(RemoteFailure.InvalidResponse))
            if (selected.value != scope) realtimeConnection = ShoppingConnection.Connecting
            publish(snapshot.list)
            selected.value = scope
            AppResult.Success(Unit)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeList(): Flow<AppResult<ShoppingList>> = selected.filterNotNull().flatMapLatest { scope ->
        if (scope == ShoppingScope.Personal) local.observeList()
        else observeShared(scope as ShoppingScope.Shared)
    }.transformWhile { result ->
        emit(result)
        selected.value != ShoppingScope.Personal || result !is AppResult.Failure
    }

    /** 한 수집 수명에 채널·재조회 작업을 묶는다. 쓰기와 같은 mutex로 오래된 응답의 덮어쓰기를 막는다. */
    private fun observeShared(scope: ShoppingScope.Shared): Flow<AppResult<ShoppingList>> = channelFlow {
        val data = remote ?: return@channelFlow
        val refreshes = Channel<Unit>(Channel.CONFLATED)
        suspend fun connection(status: ShoppingConnection) = mutex.withLock {
            currentCoroutineContext().ensureActive()
            if (selected.value != scope) return@withLock
            realtimeConnection = status
            val current = serverList.value
            if (selected.value == scope && current is AppResult.Success && current.data.scope == scope)
                serverList.value = AppResult.Success(current.data.copy(connection = status))
        }
        connection(ShoppingConnection.Connecting)
        launch {
            serverList.filterNotNull().collect { result ->
                if (result !is AppResult.Success || result.data.scope == scope) send(result)
            }
        }
        launch {
            data.changes(scope).collect { signal ->
                when (signal) {
                    ShoppingRealtimeSignal.Ready -> { connection(ShoppingConnection.Live); refreshes.trySend(Unit) }
                    ShoppingRealtimeSignal.Reconnecting -> connection(ShoppingConnection.Reconnecting)
                    ShoppingRealtimeSignal.Changed, ShoppingRealtimeSignal.Reconcile -> refreshes.trySend(Unit)
                }
            }
        }
        refreshes.trySend(Unit)
        try {
            for (ignored in refreshes) {
                var backoff = 1_000L
                while (isActive) {
                    val result = mutex.withLock {
                        currentCoroutineContext().ensureActive()
                        val loaded = if (selected.value != scope) scopeChanged() else when (val current = resolveScope()) {
                            is AppResult.Failure -> current
                            is AppResult.Success -> if (current.data != scope) scopeChanged() else data.load(scope)
                        }
                        when (loaded) {
                            is AppResult.Success -> publish(loaded.data.list)
                            is AppResult.Failure -> serverList.value = loaded
                        }
                        loaded
                    }
                    if (result is AppResult.Success) break
                    result as AppResult.Failure
                    if (result.error == AppError.Shopping(ShoppingFailure.ScopeChanged)) {
                        coroutineContext.cancelChildren()
                        return@channelFlow
                    }
                    // 재연결 신호가 오면 기다림을 줄인다. HTTP 실패로 관찰 자체를 종료하지 않는다.
                    withTimeoutOrNull(backoff) { refreshes.receive() }
                    backoff = (backoff * 2).coerceAtMost(30_000)
                }
            }
        } finally { refreshes.close() }
    }.buffer(Channel.CONFLATED)

    private fun publish(list: ShoppingList) {
        serverList.value = AppResult.Success(list.copy(connection = realtimeConnection))
    }

    override suspend fun finishShopping(confirmedIds: Set<String>, scope: ShoppingScope) = operate(scope,
        { local.finishShopping(confirmedIds, scope) }, ShoppingOperation.FINISH) {
        put("p_item_ids", JsonArray(confirmedIds.sorted().map(::JsonPrimitive)))
    }

    override suspend fun loadHistory(scope: ShoppingScope, before: ShoppingHistoryCursor?, limit: Int): AppResult<ShoppingHistoryPage> = mutex.withLock {
        if (scope != selected.value) return@withLock scopeChanged()
        if (scope == ShoppingScope.Personal) return@withLock local.loadHistory(scope, before, limit)
        when (val current = resolveScope()) {
            is AppResult.Failure -> return@withLock current
            is AppResult.Success -> if (current.data != scope) return@withLock scopeChanged()
        }
        remote?.history(scope as ShoppingScope.Shared, before, limit) ?: scopeChanged()
    }

    override suspend fun loadTrip(scope: ShoppingScope, tripId: String): AppResult<ShoppingTrip> = mutex.withLock {
        if(scope!=selected.value) return@withLock scopeChanged()
        if(scope==ShoppingScope.Personal) return@withLock local.loadTrip(scope,tripId)
        when(val current=resolveScope()) {
            is AppResult.Failure -> return@withLock current
            is AppResult.Success -> if(current.data!=scope) return@withLock scopeChanged()
        }
        remote?.trip(scope as ShoppingScope.Shared,tripId) ?: scopeChanged()
    }
    override suspend fun deleteTrip(scope: ShoppingScope, tripId: String, titleRevision: Long, receiptRevision: Long, requestId: String): AppResult<Unit> {
        if (!requestId.isShoppingUuid() || titleRevision < 0 || receiptRevision < 0) return AppResult.Failure(AppError.InvalidInput)
        return operate(scope, { local.deleteTrip(scope, tripId, titleRevision, receiptRevision, requestId) }, ShoppingOperation.DELETE_TRIP, requestId) {
            put("p_trip_id", tripId); put("p_title_revision", titleRevision); put("p_receipt_revision", receiptRevision)
        }
    }
    override suspend fun saveReceipt(scope: ShoppingScope, input: SaveShoppingReceipt): AppResult<Unit> {
        if (!input.receipt.isValid() || !input.requestId.isShoppingUuid() || input.expectedRevision < 0 || input.expectedRevision == Long.MAX_VALUE)
            return AppResult.Failure(AppError.InvalidInput)
        return operate(scope, { local.saveReceipt(scope, input) }, ShoppingOperation.SAVE_RECEIPT, requestId = input.requestId) {
            put("p_trip_id", input.tripId); put("p_create_trip", input.createTrip)
            put("p_expected_revision", input.expectedRevision)
            put("p_receipt", receiptJson.encodeToJsonElement(input.receipt.toDto()))
        }
    }
    override suspend fun renameTrip(scope: ShoppingScope, tripId: String, title: String?, expectedRevision: Long) = operate(scope,
        {local.renameTrip(scope,tripId,title,expectedRevision)},ShoppingOperation.RENAME_TRIP) {
        put("p_trip_id",tripId);put("p_title",ShoppingText.optional(title)?.let(::JsonPrimitive) ?: JsonNull)
        put("p_expected_revision",expectedRevision)
    }

    override suspend fun addItem(input: ShoppingItemInput, scope: ShoppingScope) = operate(scope,
        { local.addItem(input, scope) }, ShoppingOperation.ADD_ITEM) {
        itemInput(input); put("p_item_id", Uuid.random().toString())
    }
    override suspend fun updateItem(id: String, input: ShoppingItemInput, expectedRevision: Long, scope: ShoppingScope) = operate(scope,
        { local.updateItem(id, input, expectedRevision, scope) }, ShoppingOperation.UPDATE_ITEM) {
        itemInput(input); put("p_item_id", id); put("p_expected_content_revision", expectedRevision)
    }
    override suspend fun setPurchased(id: String, purchased: Boolean, expectedRevision: Long, scope: ShoppingScope) = operate(scope,
        { local.setPurchased(id, purchased, expectedRevision, scope) }, ShoppingOperation.SET_PURCHASED) {
        put("p_item_id", id); put("p_purchased", purchased); put("p_expected_purchase_revision", expectedRevision)
    }
    override suspend fun deleteItem(id: String, expectedRevision: Long, scope: ShoppingScope) = operate(scope,
        { local.deleteItem(id, expectedRevision, scope) }, ShoppingOperation.DELETE_ITEM) {
        put("p_item_id", id); put("p_expected_revision", expectedRevision)
    }
    override suspend fun addCategory(name: String, scope: ShoppingScope) = operate(scope,
        { local.addCategory(name, scope) }, ShoppingOperation.ADD_CATEGORY) {
        put("p_category_id", Uuid.random().toString()); put("p_name", ShoppingText.normalize(name))
    }
    override suspend fun renameCategory(category: ShoppingCategory, name: String, expectedRevision: Long, scope: ShoppingScope) = operate(scope,
        { local.renameCategory(category, name, expectedRevision, scope) }, ShoppingOperation.RENAME_CATEGORY) {
        put("p_category_id", category.id); put("p_name", ShoppingText.normalize(name)); put("p_expected_content_revision", expectedRevision)
    }
    override suspend fun deleteCategory(category: ShoppingCategory, expectedRevision: Long, expectedItemCount: Int?, scope: ShoppingScope) = operate(scope,
        { local.deleteCategory(category, expectedRevision, expectedItemCount, scope) }, ShoppingOperation.DELETE_CATEGORY) {
        put("p_category_id", category.id); put("p_expected_content_revision", expectedRevision)
        put("p_expected_item_count", expectedItemCount?.let(::JsonPrimitive) ?: JsonNull)
    }
    override suspend fun moveCategory(category: ShoppingCategory, before: ShoppingCategory?, scope: ShoppingScope) = operate(scope,
        { local.moveCategory(category, before, scope) }, ShoppingOperation.MOVE_CATEGORY) {
        put("p_category_id", category.id); put("p_before_category_id", before?.id?.let(::JsonPrimitive) ?: JsonNull)
    }

    private suspend fun operate(scope: ShoppingScope, localWrite: suspend () -> AppResult<Unit>, operation: ShoppingOperation, requestId: String? = null,
        input: JsonObjectBuilder.() -> Unit): AppResult<Unit> = mutex.withLock {
        val args=if(operation in setOf(ShoppingOperation.RENAME_TRIP, ShoppingOperation.SAVE_RECEIPT, ShoppingOperation.DELETE_TRIP)) buildJsonObject(input) else null
        val retry=pending
        if(retry!=null && (operation !in setOf(ShoppingOperation.RENAME_TRIP, ShoppingOperation.SAVE_RECEIPT, ShoppingOperation.DELETE_TRIP) || retry.operation!=operation || retry.scope!=scope || retry.arguments!=args || requestId != null && retry.requestId != requestId))
            return@withLock pendingWrite()
        if (scope != selected.value) return@withLock scopeChanged()
        if (scope == ShoppingScope.Personal) return@withLock localWrite()
        scope as ShoppingScope.Shared
        when (val current = resolveScope()) {
            is AppResult.Failure -> return@withLock current
            is AppResult.Success -> if (current.data != scope) return@withLock scopeChanged()
        }
        val result = send(retry ?: command(scope, operation, args ?: buildJsonObject(input), requestId))
        if (result is AppResult.Failure && result.error == AppError.Shopping(ShoppingFailure.PendingWrite)) return@withLock result
        // 성공 영수증이 과거 행을 담더라도 항상 현재 스냅샷을 다시 조회한다.
        when (val refreshed = remote!!.load(scope)) {
            is AppResult.Success -> publish(refreshed.data.list)
            is AppResult.Failure -> serverList.value = if (result is AppResult.Success)
                AppResult.Failure(AppError.Shopping(ShoppingFailure.SavedRefreshFailed)) else refreshed
        }
        result // 저장 성공 후 조회 실패를 저장 실패로 바꾸지 않는다.
    }

    private suspend fun resolveScope(): AppResult<ShoppingScope> {
        if (remote == null) return AppResult.Success(ShoppingScope.Personal)
        return when (val result = household.load()) {
            is AppResult.Failure -> result // 조회 실패를 미연결로 오인해 로컬에 쓰지 않는다.
            is AppResult.Success -> AppResult.Success(if (result.data.connected)
                ShoppingScope.Shared(result.data.household!!.id) else ShoppingScope.Personal)
        }
    }
    private suspend fun send(command: ShoppingCommand): AppResult<Unit> {
        pending = command // 취소되거나 응답이 유실돼도 같은 요청을 유지한다.
        return when (val result = remote!!.execute(command)) {
            is AppResult.Success -> { pending = null; result }
            is AppResult.Failure -> if (result.error is AppError.Remote || result.error == AppError.Storage) pendingWrite()
                else { pending = null; result }
        }
    }
    private fun command(scope: ShoppingScope.Shared, operation: ShoppingOperation, args: JsonObject, requestId: String? = null) =
        ShoppingCommand(scope, requestId ?: Uuid.random().toString(), operation, args)
    private fun scopeChanged() = AppResult.Failure(AppError.Shopping(ShoppingFailure.ScopeChanged))
    private fun pendingWrite() = AppResult.Failure(AppError.Shopping(ShoppingFailure.PendingWrite))
}

private fun JsonObjectBuilder.itemInput(input: ShoppingItemInput) {
    put("p_name", ShoppingText.normalize(input.name))
    put("p_quantity", ShoppingText.optional(input.quantity)?.let(::JsonPrimitive) ?: JsonNull)
    put("p_memo", ShoppingText.optional(input.memo)?.let(::JsonPrimitive) ?: JsonNull)
    put("p_category_id", input.category?.id?.let(::JsonPrimitive) ?: JsonNull)
}
