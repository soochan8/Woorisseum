package com.woorisseum.core.data.transaction.finance
import com.woorisseum.core.data.security.*
import androidx.room3.withWriteTransaction
import androidx.sqlite.SQLiteException
import com.woorisseum.core.data.local.*
import com.woorisseum.core.data.transaction.toEntity
import com.woorisseum.core.data.transaction.card.toEntity
import com.woorisseum.core.domain.auth.SessionRepository
import com.woorisseum.core.domain.common.*
import com.woorisseum.core.domain.household.HouseholdRepository
import com.woorisseum.core.domain.transaction.finance.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*

/** 서버 확인과 캐시 확정의 경계다. 네트워크를 Room 트랜잭션 안에서 실행하지 않는다. */
internal class FinanceStore(
    private val db: WoorisseumDatabase, private val sessions: SessionRepository,
    private val households: HouseholdRepository, private val remote: SupabaseFinanceDataSource?,
    private val cipher: LocalFieldCipher,
) : FinanceWorkspaceRepository {
    // 공동 금융 스냅샷/미확정 명령만 보호한다. 개인 DB 작업은 이 잠금을 사용하지 않는다.
    private val mutex = Mutex()
    private val contexts = MutableStateFlow<FinanceWorkspace?>(null)
    private val contextRevision = MutableStateFlow(0L)
    private val synchronization = MutableStateFlow(FinanceSyncState())
    override val syncState = synchronization.asStateFlow()
    private val synchronizationOwner = Mutex()

    override suspend fun synchronize() {
        if (!synchronizationOwner.tryLock()) return
        try {
            if (remote != null) synchronizeFinance(remote,contexts,
                resolve = { financeStorage { mutex.withLock { resolve(allowCache = false) } } },
                refresh = { refreshFor(it) },
                publish = { state ->
                    val scope = state.workspace
                    if (scope == null || contexts.value?.sameScope(scope) == true) synchronization.value = state
                })
        } finally {
            synchronization.value = FinanceSyncState()
            synchronizationOwner.unlock()
        }
    }

    private fun remember(workspace: FinanceWorkspace): FinanceWorkspace {
        contexts.value = workspace
        contextRevision.value += 1
        return workspace
    }
    internal fun observeWorkspaces(): Flow<AppResult<FinanceWorkspace>> = flow {
        val initial = load()
        val observedRevision = contextRevision.value
        emit(initial)
        // 최초 연결 실패 후에도 전경 재접속에서 확인한 범위가 도착하면 자동 복구한다.
        emitAll(contextRevision.filter { it > observedRevision }.map {
            AppResult.Success(requireNotNull(contexts.value))
        })
    }.distinctUntilChangedBy { result -> when(result) {
        is AppResult.Success -> result.data.userId to result.data.scope
        is AppResult.Failure -> result.error
    } }
    internal fun observeSyncError(workspace: FinanceWorkspace): Flow<AppError?> = synchronization.map {
        it.error.takeIf { _ -> it.workspace?.sameScope(workspace) == true }
    }.distinctUntilChanged()
    override suspend fun load(): AppResult<FinanceWorkspace> = financeStorage { mutex.withLock { resolve(allowCache = true) } }

    private suspend fun resolve(allowCache: Boolean): AppResult<FinanceWorkspace> {
        if (remote == null) return AppResult.Success(remember(FinanceWorkspace(null,FinanceScope.Personal)))
        val auth = sessions.ensureSession()
        if (auth is AppResult.Failure) return auth
        val user = (auth as AppResult.Success).data.userId
        val home = households.load()
        if (home is AppResult.Failure) {
            val previous = if (allowCache) db.financeDao().workspace(user) else null
            return if (previous == null) home else AppResult.Success(remember(FinanceWorkspace(user,
                previous.householdId?.let(FinanceScope::Shared) ?: FinanceScope.Personal,cached = true)))
        }
        val snapshot = (home as AppResult.Success).data
        val householdId = snapshot.household?.id?.takeIf { snapshot.connected }
        db.financeDao().saveWorkspace(FinanceWorkspaceEntity(user,householdId))
        return AppResult.Success(remember(FinanceWorkspace(user,householdId?.let(FinanceScope::Shared) ?: FinanceScope.Personal)))
    }

    override suspend fun refresh(): AppResult<Unit> {
        val result = refreshFor(null)
        if (result is AppResult.Failure) synchronization.value = FinanceSyncState(contexts.value,result.error)
        return result
    }
    private suspend fun refreshFor(expected: FinanceWorkspace?): AppResult<Unit> = financeStorage { mutex.withLock {
        val result = resolve(allowCache = false)
        if (result is AppResult.Failure) return@withLock result
        val workspace = (result as AppResult.Success).data
        if (expected != null && !workspace.sameScope(expected)) return@withLock scopeChanged()
        val scope = workspace.scope as? FinanceScope.Shared ?: return@withLock AppResult.Success(Unit)
        val user = requireNotNull(workspace.userId)
        val pending = readPending(user)
        if (pending != null) {
            if (pending.householdId != scope.householdId) return@withLock scopeChanged()
            val confirmed = confirm(pending)
            if (confirmed is AppResult.Failure) return@withLock confirmed
        }
        when (val snapshot = requireNotNull(remote).snapshot(scope.householdId)) {
            is AppResult.Failure -> snapshot
            is AppResult.Success -> {
                // Mapper 검증을 모두 끝낸 뒤 하나의 트랜잭션으로 교체한다.
                val cards = snapshot.data.cards.filterNot { it.deleted() }.map { it.toFinanceCard(user,scope).toEntity().copy(cacheUserId=user) }
                val expenses = snapshot.data.expenses.filterNot { it.deleted() }.map { it.toFinanceExpense(user,scope).toEntity().copy(cacheUserId=user) }
                financeCheck(cards.distinctBy { it.id }.size == cards.size && expenses.distinctBy { it.id }.size == expenses.size)
                db.withWriteTransaction {
                    cards.forEach { cacheCard(it) }
                    expenses.forEach { db.expenseDao().cache(cipher.sealExpense(it)) }
                    val expenseIds = expenses.map { it.id }.toSet()
                    db.expenseDao().cached(user,scope.householdId).filter { it.id !in expenseIds }.forEach { db.expenseDao().deleteCached(it.id) }
                    val cardIds = cards.map { it.id }.toSet()
                    db.cardDao().cached(user,scope.householdId).filter { it.id !in cardIds }.forEach { db.cardDao().delete(it.id) }
                }
                AppResult.Success(Unit)
            }
        }
    } }

    suspend fun execute(scope: FinanceScope.Shared, requestId: String, operation: String,
        input: JsonObject): AppResult<JsonObject> = financeStorage { mutex.withLock {
        val result = resolve(allowCache = false)
        if (result is AppResult.Failure) return@withLock if (result.error == AppError.NotFound)
            AppResult.Failure(AppError.Remote(RemoteFailure.Authentication)) else result
        val workspace = (result as AppResult.Success).data
        if (workspace.scope != scope) return@withLock scopeChanged()
        val user = requireNotNull(workspace.userId)
        val command = FinancePendingEntity(user,scope.householdId,requestId,operation,input.toString())
        val pending = readPending(user)
        if (pending != null && pending != command) {
            if (pending.householdId != scope.householdId) return@withLock scopeChanged()
            val previous = confirm(pending)
            if (previous is AppResult.Failure) return@withLock previous
        }
        if (readPending(user) == null) db.financeDao().insertPending(command.copy(payload = requireNotNull(cipher.seal(command.payload,"pending:${command.userId}:${command.requestId}"))))
        confirm(command)
    } }

    private suspend fun confirm(command: FinancePendingEntity): AppResult<JsonObject> = try {
        confirmAndCache(command)
    } catch (_: SQLiteException) { pendingWrite()
    } catch (_: InvalidFinanceResponse) { pendingWrite() }

    private suspend fun confirmAndCache(command: FinancePendingEntity): AppResult<JsonObject> {
        val result = requireNotNull(remote).execute(command)
        if (result is AppResult.Failure) {
            if (command.operation == "DELETE_EXPENSE" && result.error == AppError.NotFound) {
                // 검증된 공간에서 이미 삭제됐다는 서버 응답도 삭제 확정이다.
                val id = financeId(command.userId,command.householdId,
                    (Json.parseToJsonElement(command.payload) as JsonObject).text("id"))
                db.withWriteTransaction {
                    db.expenseDao().deleteCached(id)
                    db.financeDao().clearPending(command.userId,command.requestId)
                }
                return AppResult.Success(buildJsonObject {})
            }
            // 네트워크·응답 해석 실패는 서버 반영 여부를 알 수 없으므로 원래 명령을 보존한다.
            if (result.error is AppError.Remote) return pendingWrite()
            db.financeDao().clearPending(command.userId,command.requestId)
            return result
        }
        val row = (result as AppResult.Success).data
        val scope = FinanceScope.Shared(command.householdId)
        db.withWriteTransaction {
            when (command.operation) {
                "ADD_CARD", "UPDATE_CARD", "DELETE_CARD" -> {
                    val card = row.toFinanceCard(command.userId,scope).toEntity().copy(cacheUserId=command.userId)
                    val old = db.cardDao().findById(card.id)
                    if (old == null || old.revision <= card.revision) {
                        if (row.deleted()) db.cardDao().delete(card.id) else cacheCard(card)
                    }
                }
                "BATCH_UPDATE_EXPENSES" -> {
                    val items=row["expenses"] as? JsonArray ?: throw InvalidFinanceResponse()
                    val input=Json.parseToJsonElement(command.payload) as JsonObject
                    val targets=input["targets"] as? JsonArray ?: throw InvalidFinanceResponse()
                    financeCheck(items.size==targets.size && items.size in 1..com.woorisseum.core.domain.transaction.model.MAX_EXPENSE_BATCH_SIZE)
                    val expenses=items.map { (it as? JsonObject ?: throw InvalidFinanceResponse()).toFinanceExpense(command.userId,scope).toEntity().copy(cacheUserId=command.userId) }
                    financeCheck(expenses.map { it.id }.toSet()==targets.map {
                        financeId(command.userId,command.householdId,(it as JsonObject).text("id"))
                    }.toSet())
                    expenses.forEach { expense ->
                        val old=db.expenseDao().findById(expense.id)
                        if(old==null || old.revision<=expense.revision) db.expenseDao().cache(cipher.sealExpense(expense))
                    }
                }
                "ADD_EXPENSE", "UPDATE_EXPENSE", "DELETE_EXPENSE", "SET_EXPENSE_TAGS" -> {
                    val expense = row.toFinanceExpense(command.userId,scope).toEntity().copy(cacheUserId=command.userId)
                    val old = db.expenseDao().findById(expense.id)
                    if (old == null || old.revision <= expense.revision) {
                        if (row.deleted()) db.expenseDao().deleteCached(expense.id) else db.expenseDao().cache(cipher.sealExpense(expense))
                    }
                }
                else -> throw InvalidFinanceResponse()
            }
            db.financeDao().clearPending(command.userId,command.requestId)
        }
        return AppResult.Success(row)
    }

    private suspend fun readPending(user: String): FinancePendingEntity? = db.financeDao().pending(user)?.let {
        it.copy(payload = requireNotNull(cipher.open(it.payload,"pending:${it.userId}:${it.requestId}")))
    }
    private suspend fun cacheCard(plain: CardEntity) {
        val row = cipher.sealCard(plain)
        val dao = db.cardDao()
        if (dao.findById(row.id) == null) dao.insert(row)
        else dao.updateCached(row.id,row.alias,row.issuer,row.ownerId,row.ownerName,row.ownerEmoji,row.kind,row.revision,row.lastFour)
    }
}

internal fun scopeChanged() = AppResult.Failure(AppError.Finance(FinanceFailure.ScopeChanged))
internal fun pendingWrite() = AppResult.Failure(AppError.Finance(FinanceFailure.PendingWrite))
internal suspend fun <T> financeStorage(block: suspend () -> AppResult<T>): AppResult<T> = try { block()
} catch (_: LocalCryptoException) { AppResult.Failure(AppError.Storage)
} catch (_: SQLiteException) { AppResult.Failure(AppError.Storage)
} catch (_: InvalidFinanceResponse) { AppResult.Failure(AppError.Remote(RemoteFailure.InvalidResponse))
} catch (_: SerializationException) { AppResult.Failure(AppError.Remote(RemoteFailure.InvalidResponse)) }

internal fun FinanceWorkspace.sameScope(other: FinanceWorkspace) = userId == other.userId && scope == other.scope
