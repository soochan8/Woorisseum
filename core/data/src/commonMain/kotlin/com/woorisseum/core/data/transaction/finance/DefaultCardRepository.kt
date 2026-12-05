package com.woorisseum.core.data.transaction.finance

import com.woorisseum.core.data.local.WoorisseumDatabase
import com.woorisseum.core.data.transaction.card.LocalCardRepository
import com.woorisseum.core.data.transaction.card.toDomain
import com.woorisseum.core.domain.common.*
import com.woorisseum.core.domain.transaction.card.*
import com.woorisseum.core.domain.transaction.finance.*
import com.woorisseum.core.domain.transaction.model.ExpenseSpender
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*

internal class DefaultCardRepository(private val db: WoorisseumDatabase, private val local: LocalCardRepository,
    private val store: FinanceStore) : CardRepository {
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observeCards(): Flow<AppResult<List<RegisteredCard>>> = store.observeWorkspaces().flatMapLatest { context ->
        when(context) {
            is AppResult.Failure -> flowOf(context)
            is AppResult.Success -> observeWorkspace(context.data)
        }
    }.catch { error ->
        when(error) {
            is androidx.sqlite.SQLiteException, is com.woorisseum.core.data.transaction.card.InvalidCardRecord -> emit(AppResult.Failure(AppError.Storage))
            else -> throw error
        }
    }
    private fun observeWorkspace(workspace: FinanceWorkspace): Flow<AppResult<List<RegisteredCard>>> = flow {
        val scope=workspace.scope as? FinanceScope.Shared
        if(scope==null) { emitAll(local.observeCards()); return@flow }
        val source=db.cardDao().observeVisible(requireNotNull(workspace.userId),scope.householdId).map { rows -> rows.map { it.toDomain() } }
        when(val refreshed=store.refresh()) {
            is AppResult.Failure -> { emit(AppResult.Success(source.first())); emit(refreshed) }
            is AppResult.Success -> Unit
        }
        emitAll(combine(source,store.observeSyncError(workspace)) { rows,error -> rows to error }.transform { (rows,error) ->
            emit(AppResult.Success(rows))
            if (error != null) emit(AppResult.Failure(error))
        }.distinctUntilChanged())
    }
    override suspend fun addCard(alias: String, issuer: String, owner: ExpenseSpender?, kind: CardKind?,
        scope: FinanceScope, requestId: String?): AppResult<RegisteredCard> {
        if (scope==FinanceScope.Personal) {
            val context=store.load()
            if(context is AppResult.Failure) return context
            if((context as AppResult.Success).data.scope!=scope || context.data.cached) return scopeChanged()
            return local.addCard(alias,issuer,owner,kind)
        }
        return writeCard(scope as FinanceScope.Shared,requestId,"ADD_CARD",null,alias,issuer,owner,kind,null)
    }
    override suspend fun updateCard(id: String, alias: String, issuer: String, owner: ExpenseSpender?, kind: CardKind?,
        scope: FinanceScope, requestId: String?, expectedRevision: Long?): AppResult<RegisteredCard> {
        if(scope==FinanceScope.Personal) {
            val row=db.cardDao().findById(id)
            if(row?.householdId!=null) return scopeChanged()
            return local.updateCard(id,alias,issuer,owner,kind)
        }
        return writeCard(scope as FinanceScope.Shared,requestId,"UPDATE_CARD",id,alias,issuer,owner,kind,expectedRevision)
    }
    private suspend fun writeCard(scope: FinanceScope.Shared,requestId: String?,operation: String,id: String?,
        alias: String,issuer: String,owner: ExpenseSpender?,kind: CardKind?,version: Long?): AppResult<RegisteredCard> = financeStorage {
        if(requestId==null) return@financeStorage AppResult.Failure(AppError.InvalidInput)
        val context=store.load()
        if(context is AppResult.Failure) return@financeStorage context
        val workspace=(context as AppResult.Success).data
        if(workspace.scope!=scope) return@financeStorage scopeChanged()
        val user=requireNotNull(workspace.userId)
        val server=try { id?.let { serverId(it,user,scope) } ?: requestId }
            catch (_: IllegalArgumentException) { return@financeStorage scopeChanged() }
        val args=buildJsonObject {
            put("id",server);put("alias",alias);put("issuer",issuer)
            put("owner_id",owner?.userId?.let(::JsonPrimitive) ?: JsonNull)
            put("kind",kind?.name?.let(::JsonPrimitive) ?: JsonNull)
            version?.let { put("expected_revision",it.toString()) }
        }
        when(val result=store.execute(scope,requestId,operation,args)) {
            is AppResult.Failure -> result
            is AppResult.Success -> AppResult.Success(result.data.toFinanceCard(user,scope))
        }
    }
    override suspend fun deleteCard(id: String,scope: FinanceScope,requestId: String?,expectedRevision: Long?): AppResult<Unit> = financeStorage {
        if(scope==FinanceScope.Personal) {
            val row=db.cardDao().findById(id)
            if(row?.householdId!=null) return@financeStorage scopeChanged()
            return@financeStorage local.deleteCard(id)
        }
        if(requestId==null || expectedRevision==null) return@financeStorage AppResult.Failure(AppError.InvalidInput)
        val context=store.load()
        if(context is AppResult.Failure) return@financeStorage context
        val workspace=(context as AppResult.Success).data
        if(workspace.scope!=scope) return@financeStorage scopeChanged()
        val user=requireNotNull(workspace.userId)
        val shared=scope as FinanceScope.Shared
        val server=try { serverId(id,user,shared) } catch (_: IllegalArgumentException) { return@financeStorage scopeChanged() }
        when(val result=store.execute(shared,requestId,"DELETE_CARD",buildJsonObject {
            put("id",server);put("expected_revision",expectedRevision.toString())
        })) { is AppResult.Failure -> result; is AppResult.Success -> AppResult.Success(Unit) }
    }
}
