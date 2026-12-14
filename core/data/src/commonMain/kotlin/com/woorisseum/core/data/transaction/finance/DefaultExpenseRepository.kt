package com.woorisseum.core.data.transaction.finance

import com.woorisseum.core.data.local.WoorisseumDatabase
import com.woorisseum.core.data.security.*
import com.woorisseum.core.data.transaction.LocalExpenseRepository
import com.woorisseum.core.data.transaction.toDomain
import com.woorisseum.core.domain.common.*
import com.woorisseum.core.domain.transaction.finance.*
import com.woorisseum.core.domain.transaction.model.*
import com.woorisseum.core.domain.transaction.repository.ExpenseRepository
import com.woorisseum.core.domain.transaction.search.ExpenseSearch
import kotlinx.coroutines.flow.*
import kotlinx.datetime.YearMonth
import kotlin.uuid.Uuid

/** 개인 원본은 유지하고 현재 사용자·공간의 공동 캐시만 함께 조회한다. */
internal class DefaultExpenseRepository(private val db: WoorisseumDatabase, private val local: LocalExpenseRepository,
    private val store: FinanceStore, private val cipher: LocalFieldCipher) : ExpenseRepository {
    override suspend fun updateExpenses(targets: List<ExpenseBatchTarget>, scope: FinanceScope,
        patch: ExpenseBatchPatch, requestId: String): AppResult<Unit> = financeStorage {
        if (!patch.isValid() || targets.isEmpty() || targets.size > MAX_EXPENSE_BATCH_SIZE ||
            targets.distinctBy { it.id }.size != targets.size || targets.any { it.revision<0 || it.revision==Long.MAX_VALUE })
            return@financeStorage AppResult.Failure(AppError.InvalidInput)
        if (scope==FinanceScope.Personal) return@financeStorage local.updateExpenses(targets,scope,patch,requestId)
        val context=store.load()
        if (context is AppResult.Failure) return@financeStorage context
        val workspace=(context as AppResult.Success).data
        if (workspace.scope!=scope || workspace.userId==null) return@financeStorage scopeChanged()
        val user=requireNotNull(workspace.userId)
        val shared=scope as FinanceScope.Shared
        val args=try { expenseBatchInput(targets,patch,user,shared) }
            catch (_: IllegalArgumentException) { return@financeStorage AppResult.Failure(AppError.InvalidInput) }
        when(val result=store.execute(shared,requestId,"BATCH_UPDATE_EXPENSES",args)) {
            is AppResult.Failure -> result
            is AppResult.Success -> AppResult.Success(Unit)
        }
    }

    override suspend fun addExpense(input: NewExpense): AppResult<Expense> {
        if (input.scope == FinanceScope.Personal) {
            val workspace = store.load()
            if (workspace is AppResult.Failure) return workspace
            if ((workspace as AppResult.Success).data.scope != FinanceScope.Personal || workspace.data.cached) return scopeChanged()
            return local.addExpense(input)
        }
        val scope = input.scope as FinanceScope.Shared
        val workspace = store.load()
        if (workspace is AppResult.Failure) return workspace
        val user = (workspace as AppResult.Success).data.userId ?: return scopeChanged()
        if (workspace.data.scope != scope) return scopeChanged()
        return financeStorage {
            val requestId = input.requestId ?: return@financeStorage AppResult.Failure(AppError.InvalidInput)
            val args = try { input.financeInput(requestId,user,scope) } catch (_: IllegalArgumentException) { return@financeStorage AppResult.Failure(AppError.InvalidInput) }
            when (val result = store.execute(scope,requestId,"ADD_EXPENSE",args)) {
                is AppResult.Failure -> result
                is AppResult.Success -> AppResult.Success(result.data.toFinanceExpense(user,scope))
            }
        }
    }
    override suspend fun getExpense(id: String): AppResult<Expense> = financeStorage {
        if (!id.startsWith("finance/")) return@financeStorage local.getExpense(id)
        val context = store.load()
        if (context is AppResult.Failure) return@financeStorage context
        val workspace = (context as AppResult.Success).data
        val scope = workspace.scope as? FinanceScope.Shared ?: return@financeStorage scopeChanged()
        val user = requireNotNull(workspace.userId)
        // 단건은 온라인 최신 값을 우선한다. 실패 시 확인된 같은 사용자의 캐시만 읽는다.
        val refreshed = store.refresh()
        val row = db.expenseDao().findById(id)?.takeIf { it.householdId==scope.householdId && it.cacheUserId==user }
        row?.let { AppResult.Success(cipher.openExpense(it).toDomain()) } ?: (refreshed as? AppResult.Failure) ?: AppResult.Failure(AppError.NotFound)
    }
    override suspend fun updateExpense(id: String, input: NewExpense, expectedRevision: Long): AppResult<Expense> {
        if (input.scope == FinanceScope.Personal) return local.updateExpense(id,input,expectedRevision)
        val scope = input.scope as FinanceScope.Shared
        val context = store.load()
        if (context is AppResult.Failure) return context
        val workspace = (context as AppResult.Success).data
        val user = workspace.userId ?: return scopeChanged()
        if (workspace.scope!=scope) return scopeChanged()
        return financeStorage {
            val requestId = input.requestId ?: return@financeStorage AppResult.Failure(AppError.InvalidInput)
            val args = try { input.financeInput(serverId(id,user,scope),user,scope,expectedRevision) }
                catch (_: IllegalArgumentException) { return@financeStorage AppResult.Failure(AppError.InvalidInput) }
            when (val result=store.execute(scope,requestId,"UPDATE_EXPENSE",args)) {
                is AppResult.Failure -> result
                is AppResult.Success -> AppResult.Success(result.data.toFinanceExpense(user,scope))
            }
        }
    }
    override suspend fun deleteExpense(id: String, scope: FinanceScope, expectedRevision: Long, requestId: String): AppResult<Unit> = financeStorage {
        if (id.isBlank() || expectedRevision < 0) return@financeStorage AppResult.Failure(AppError.InvalidInput)
        if (scope == FinanceScope.Personal) return@financeStorage local.deleteExpense(id,scope,expectedRevision,requestId)
        val context = store.load()
        if (context is AppResult.Failure) return@financeStorage context
        val workspace = (context as AppResult.Success).data
        if (workspace.scope != scope) return@financeStorage scopeChanged()
        val user = workspace.userId ?: return@financeStorage scopeChanged()
        val shared = scope as FinanceScope.Shared
        val remoteId = try { serverId(id,user,shared) } catch (_: IllegalArgumentException) { return@financeStorage scopeChanged() }
        val result = store.execute(shared,requestId,"DELETE_EXPENSE",kotlinx.serialization.json.buildJsonObject {
            put("id",kotlinx.serialization.json.JsonPrimitive(remoteId))
            put("expected_revision",kotlinx.serialization.json.JsonPrimitive(expectedRevision.toString()))
        })
        when (result) {
            is AppResult.Success -> AppResult.Success(Unit)
            is AppResult.Failure -> result
        }
    }

    override suspend fun setExpenseTags(id: String, scope: FinanceScope,
        tags: Set<ExpenseTag>, expectedRevision: Long, requestId: String): AppResult<Expense> = financeStorage {
        if (scope == FinanceScope.Personal) return@financeStorage local.setExpenseTags(id,scope,tags,expectedRevision,requestId)
        val context = store.load()
        if (context is AppResult.Failure) return@financeStorage context
        val workspace = (context as AppResult.Success).data
        if (workspace.scope != scope) return@financeStorage scopeChanged()
        val user = workspace.userId ?: return@financeStorage scopeChanged()
        val shared = scope as FinanceScope.Shared
        val remoteId = try { serverId(id,user,shared) } catch (_: IllegalArgumentException) { return@financeStorage scopeChanged() }
        when(val result = store.execute(shared,requestId,"SET_EXPENSE_TAGS",kotlinx.serialization.json.buildJsonObject {
            put("id",kotlinx.serialization.json.JsonPrimitive(remoteId))
            put("expected_revision",kotlinx.serialization.json.JsonPrimitive(expectedRevision.toString()))
            put("tags",kotlinx.serialization.json.JsonArray(tags.map { kotlinx.serialization.json.JsonPrimitive(it.name) }.sortedBy { it.content }))
        })) {
            is AppResult.Failure -> result
            is AppResult.Success -> AppResult.Success(result.data.toFinanceExpense(user,shared))
        }
    }

    override fun observeExpenses(month: YearMonth) = observeExpenses(ExpenseSearch(month=month))
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observeExpenses(search: ExpenseSearch): Flow<AppResult<List<Expense>>> = flow {
        val start=search.start; val end=search.endInclusive
        if (start!=null && end!=null && start>end) {
            emit(AppResult.Failure(AppError.InvalidInput)); return@flow
        }
        emitAll(store.observeWorkspaces().flatMapLatest { context -> when(context) {
            is AppResult.Failure -> flowOf(context)
            is AppResult.Success -> observeWorkspace(context.data,search)
        } })
    }.catch { error ->
        when (error) {
            is LocalCryptoException, is androidx.sqlite.SQLiteException, is com.woorisseum.core.data.transaction.InvalidExpenseRecord -> emit(AppResult.Failure(AppError.Storage))
            else -> throw error
        }
    }

    private fun observeWorkspace(workspace: FinanceWorkspace, search: ExpenseSearch): Flow<AppResult<List<Expense>>> = flow {
        val scope=workspace.scope as? FinanceScope.Shared
        if (scope==null) { emitAll(local.observeExpenses(search)); return@flow }
        val source=db.expenseDao().observeVisible(requireNotNull(workspace.userId),scope.householdId).map { rows ->
            rows.map { cipher.openExpense(it).toDomain() }.filter(search::matches)
        }
        emit(AppResult.Success(source.first()))
        val refreshed=store.refresh()
        if (refreshed is AppResult.Failure) emit(refreshed)
        emitAll(combine(source,store.observeSyncError(workspace)) { rows,error -> rows to error }.transform { (rows,error) ->
            emit(AppResult.Success(rows))
            if (error != null) emit(AppResult.Failure(error))
        }.distinctUntilChanged())
    }

    override fun observeExpense(id: String): Flow<AppResult<Expense>> {
        if (!id.startsWith("finance/")) return local.observeExpense(id)
        return observeExpenses(ExpenseSearch()).map { result ->
        when(result) {
            is AppResult.Failure -> result
            is AppResult.Success -> result.data.firstOrNull { it.id==id }?.let { AppResult.Success(it) }
                ?: AppResult.Failure(AppError.NotFound)
        }
        }.distinctUntilChanged()
    }
}
