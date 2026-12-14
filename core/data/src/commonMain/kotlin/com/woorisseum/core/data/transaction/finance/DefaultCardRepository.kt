package com.woorisseum.core.data.transaction.finance
import com.woorisseum.core.data.security.*
import com.woorisseum.core.data.local.WoorisseumDatabase
import com.woorisseum.core.data.transaction.card.LocalCardRepository
import com.woorisseum.core.data.transaction.card.toDomain
import com.woorisseum.core.domain.common.*
import com.woorisseum.core.domain.transaction.card.*
import com.woorisseum.core.domain.transaction.finance.*
import com.woorisseum.core.domain.transaction.model.ExpenseSpender
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.uuid.Uuid
import kotlinx.serialization.json.*

internal class DefaultCardRepository(private val db: WoorisseumDatabase, private val local: LocalCardRepository,
    private val store: FinanceStore, private val cipher: LocalFieldCipher) : CardRepository {
    private val sharingMutex = Mutex()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observeCards(): Flow<AppResult<List<RegisteredCard>>> = store.observeWorkspaces().flatMapLatest { context ->
        when(context) {
            is AppResult.Failure -> flowOf(context)
            is AppResult.Success -> observeWorkspace(context.data)
        }
    }.catch { error ->
        when(error) {
            is LocalCryptoException, is androidx.sqlite.SQLiteException, is com.woorisseum.core.data.transaction.card.InvalidCardRecord -> emit(AppResult.Failure(AppError.Storage))
            else -> throw error
        }
    }
    private fun observeWorkspace(workspace: FinanceWorkspace): Flow<AppResult<List<RegisteredCard>>> = flow {
        val scope=workspace.scope as? FinanceScope.Shared
        if(scope==null) { emitAll(local.observeCards()); return@flow }
        val source=db.cardDao().observeVisible(requireNotNull(workspace.userId),scope.householdId).map { rows -> rows.map { cipher.openCard(it).toDomain() } }
        when(val refreshed=store.refresh()) {
            is AppResult.Failure -> { emit(AppResult.Success(source.first())); emit(refreshed) }
            is AppResult.Success -> Unit
        }
        val shared = connectExistingCards(workspace, scope)
        emitAll(combine(source,store.observeSyncError(workspace)) { rows,error -> rows to error }.transform { (rows,error) ->
            emit(AppResult.Success(rows))
            if (error != null) emit(AppResult.Failure(error))
            else if (shared is AppResult.Failure) emit(shared)
        }.distinctUntilChanged())
    }
    /** 한 번 연결한 원본은 다시 생성하지 않는다. 카드·사진·과거 지출 원본은 그대로 보존한다. */
    private suspend fun connectExistingCards(workspace: FinanceWorkspace, scope: FinanceScope.Shared): AppResult<Unit> = financeStorage {
        sharingMutex.withLock {
            val user = requireNotNull(workspace.userId)
            val links = db.cardSharingDao()
            var connected = false
            var error: AppError? = null
            for (row in db.cardDao().personalCards()) {
                val card = cipher.openCard(row).toDomain()
                var link = links.find(card.id, user, scope.householdId)
                if (link?.sharedCardId != null) continue
                if (link == null) {
                    val owner = card.owner ?: continue
                    val kind = card.kind ?: continue
                    val request = Uuid.random().toString()
                    val payload = buildJsonObject {
                        put("id",request); put("alias",card.alias); put("issuer",card.issuer)
                        put("owner_id",owner.userId); put("kind",kind.name)
                        put("last_four",card.lastFour?.let(::JsonPrimitive) ?: JsonNull)
                    }
                    link = com.woorisseum.core.data.local.CardSharingEntity(card.id,user,scope.householdId,request,requireNotNull(cipher.seal(payload.toString(),"sharing:$request")))
                    links.insert(link)
                }
                val pending = link.copy(payload = requireNotNull(cipher.open(link.payload,"sharing:${link.requestId}")))
                when (val result = store.execute(scope,pending.requestId,"ADD_CARD",Json.parseToJsonElement(pending.payload) as JsonObject)) {
                    is AppResult.Success -> {
                        val id = result.data.toFinanceCard(user,scope).id
                        if (links.complete(card.id,user,scope.householdId,pending.requestId,id) != 1)
                            return@withLock AppResult.Failure(AppError.Storage)
                        connected = true
                    }
                    is AppResult.Failure -> {
                        if (result.error is AppError.Remote || result.error == AppError.Finance(FinanceFailure.PendingWrite)) return@withLock result
                        links.removeUncommitted(card.id,user,scope.householdId)
                        error = result.error
                    }
                }
            }
            // 예전 요청의 성공 응답을 재확인한 경우에도 서버의 현재 삭제 상태를 다시 반영한다.
            if (connected) {
                val refreshed = store.refresh()
                if (refreshed is AppResult.Failure) return@withLock refreshed
            }
            error?.let { AppResult.Failure(it) } ?: AppResult.Success(Unit)
        }
    }

    override suspend fun addCard(alias: String, issuer: String, owner: ExpenseSpender?, kind: CardKind?,
        scope: FinanceScope, requestId: String?, lastFour: String?): AppResult<RegisteredCard> {
        if (scope==FinanceScope.Personal) {
            val context=store.load()
            if(context is AppResult.Failure) return context
            if((context as AppResult.Success).data.scope!=scope || context.data.cached) return scopeChanged()
            return local.addCard(alias,issuer,owner,kind,lastFour = lastFour)
        }
        return writeCard(scope as FinanceScope.Shared,requestId,"ADD_CARD",null,alias,issuer,owner,kind,null,lastFour)
    }
    override suspend fun updateCard(id: String, alias: String, issuer: String, owner: ExpenseSpender?, kind: CardKind?,
        scope: FinanceScope, requestId: String?, expectedRevision: Long?, lastFour: String?): AppResult<RegisteredCard> {
        if(scope==FinanceScope.Personal) {
            val row=db.cardDao().findById(id)
            if(row?.householdId!=null) return scopeChanged()
            return local.updateCard(id,alias,issuer,owner,kind,lastFour = lastFour)
        }
        return writeCard(scope as FinanceScope.Shared,requestId,"UPDATE_CARD",id,alias,issuer,owner,kind,expectedRevision,lastFour)
    }
    private suspend fun writeCard(scope: FinanceScope.Shared,requestId: String?,operation: String,id: String?,
        alias: String,issuer: String,owner: ExpenseSpender?,kind: CardKind?,version: Long?,lastFour: String?): AppResult<RegisteredCard> = financeStorage {
        if(lastFour != null && !Regex("[0-9]{4}").matches(lastFour)) return@financeStorage AppResult.Failure(AppError.InvalidInput)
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
            put("last_four", lastFour?.let(::JsonPrimitive) ?: JsonNull)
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
