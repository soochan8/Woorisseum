package com.woorisseum.core.data.transaction

import androidx.room3.withWriteTransaction
import androidx.sqlite.SQLiteException
import com.woorisseum.core.data.security.*
import com.woorisseum.core.data.transaction.card.toDomain
import com.woorisseum.core.data.transaction.card.InvalidCardRecord
import com.woorisseum.core.domain.transaction.model.spenderFor
import com.woorisseum.core.data.local.ExpenseEntity
import com.woorisseum.core.data.local.WoorisseumDatabase
import com.woorisseum.core.domain.common.AppError
import com.woorisseum.core.domain.common.AppResult
import com.woorisseum.core.domain.transaction.model.*
import com.woorisseum.core.domain.transaction.model.Expense
import com.woorisseum.core.domain.transaction.model.NewExpense
import com.woorisseum.core.domain.transaction.model.PaymentMethod
import com.woorisseum.core.domain.transaction.model.isValidExpenseAmount
import com.woorisseum.core.domain.transaction.repository.ExpenseRepository
import com.woorisseum.core.domain.transaction.search.ExpenseSearch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.datetime.YearMonth
import kotlin.uuid.Uuid

/** 카드 확인과 지출 저장을 같은 쓰기 트랜잭션에서 확정한다. */
internal class LocalExpenseRepository(private val database: WoorisseumDatabase, private val cipher: LocalFieldCipher) : ExpenseRepository {
    private val dao = database.expenseDao()

    override suspend fun updateExpenses(targets: List<ExpenseBatchTarget>, scope: com.woorisseum.core.domain.transaction.finance.FinanceScope,
        patch: ExpenseBatchPatch, requestId: String): AppResult<Unit> {
        if (scope != com.woorisseum.core.domain.transaction.finance.FinanceScope.Personal || !patch.isValid() ||
            targets.isEmpty() || targets.size > MAX_EXPENSE_BATCH_SIZE || targets.distinctBy { it.id }.size != targets.size ||
            targets.any { it.revision < 0 || it.revision == Long.MAX_VALUE }) return AppResult.Failure(AppError.InvalidInput)
        return try { storageResult { database.withWriteTransaction {
            val originals = mutableListOf<Expense>()
            for (target in targets) {
                val row = dao.findById(target.id)?.takeIf { it.householdId == null }
                    ?: return@withWriteTransaction AppResult.Failure(AppError.NotFound)
                if (row.revision != target.revision) return@withWriteTransaction AppResult.Failure(AppError.Conflict)
                originals += cipher.openExpense(row).toDomain()
            }
            val payment = patch.paymentMethod?.let { resolvePayment(it) }
            if (patch.paymentMethod != null && payment == null || payment is PaymentMethod.Card && payment.owner == null)
                return@withWriteTransaction AppResult.Failure(AppError.InvalidInput)
            val updated = originals.map { it.withBatchPatch(patch,payment).copy(revision=it.revision+1) }
            for (expense in updated) {
                val row=cipher.sealExpense(expense.toEntity())
                if (dao.update(row.id,row.revision-1,row.amount,row.dateEpochDay,row.merchant,row.category,row.paymentType,
                    row.cardId,row.cardName,row.cardIssuer,row.memo,row.spenderId,row.spenderName,row.spenderEmoji,row.tags,row.cardOwnerSnapshot)!=1)
                    throw BatchWriteConflict()
            }
            AppResult.Success(Unit)
        } } } catch (_: BatchWriteConflict) { AppResult.Failure(AppError.Conflict) }
    }


    override suspend fun addExpense(input: NewExpense): AppResult<Expense> {
        if (input.allowCardSpenderOverride || input.scope != com.woorisseum.core.domain.transaction.finance.FinanceScope.Personal || !input.isValid()) return AppResult.Failure(AppError.InvalidInput)
        return storageResult {
            database.withWriteTransaction {
                val id = input.requestId ?: Uuid.random().toString()
                if (input.requestId != null) {
                    try { Uuid.parse(id) } catch (_: IllegalArgumentException) { return@withWriteTransaction AppResult.Failure(AppError.InvalidInput) }
                    dao.findById(id)?.let { row ->
                        val existing = cipher.openExpense(row).toDomain()
                        val same = row.householdId == null && existing.amount == input.amount && existing.date == input.date &&
                            existing.merchant == input.merchant?.trim()?.takeIf(String::isNotEmpty) &&
                            existing.memo == input.memo?.trim()?.takeIf(String::isNotEmpty) && existing.category == input.category &&
                            existing.tags == input.tags && existing.spender?.userId == input.spender?.userId &&
                            (existing.paymentMethod as? PaymentMethod.Card)?.cardId == (input.paymentMethod as? PaymentMethod.Card)?.cardId &&
                            existing.paymentMethod::class == input.paymentMethod::class
                        return@withWriteTransaction if (same) AppResult.Success(existing) else AppResult.Failure(AppError.Conflict)
                    }
                }
                val payment = resolvePayment(input.paymentMethod)
                    ?: return@withWriteTransaction AppResult.Failure(AppError.InvalidInput)
                if (payment is PaymentMethod.Card && payment.owner == null) {
                    return@withWriteTransaction AppResult.Failure(AppError.InvalidInput)
                }
                if (payment is PaymentMethod.Card && input.spender?.userId != payment.owner?.userId) {
                    return@withWriteTransaction AppResult.Failure(AppError.Conflict)
                }
                val expense = input.toExpense(id, payment, revision = 0)
                dao.insert(cipher.sealExpense(expense.toEntity()))
                AppResult.Success(expense)
            }
        }
    }

    override suspend fun getExpense(id: String): AppResult<Expense> = storageResult {
        dao.findById(id)?.takeIf { it.householdId == null }?.let { AppResult.Success(cipher.openExpense(it).toDomain()) }
            ?: AppResult.Failure(AppError.NotFound)
    }

    override suspend fun updateExpense(id: String, input: NewExpense, expectedRevision: Long): AppResult<Expense> {
        if (input.scope != com.woorisseum.core.domain.transaction.finance.FinanceScope.Personal || !input.isValid() || expectedRevision < 0 || expectedRevision == Long.MAX_VALUE) {
            return AppResult.Failure(AppError.InvalidInput)
        }
        return storageResult {
            database.withWriteTransaction {
                val original = dao.findById(id)?.takeIf { it.householdId == null }?.let { cipher.openExpense(it).toDomain() }
                    ?: return@withWriteTransaction AppResult.Failure(AppError.NotFound)
                if (original.revision != expectedRevision) {
                    return@withWriteTransaction AppResult.Failure(AppError.Conflict)
                }
                val payment = resolvePayment(input.paymentMethod, original.paymentMethod)
                    ?: return@withWriteTransaction AppResult.Failure(AppError.InvalidInput)
                val sameHistoricalCard = payment is PaymentMethod.Card &&
                    (original.paymentMethod as? PaymentMethod.Card)?.cardId == payment.cardId
                if (payment is PaymentMethod.Card && !sameHistoricalCard && payment.owner == null) {
                    return@withWriteTransaction AppResult.Failure(AppError.InvalidInput)
                }
                if (payment is PaymentMethod.Card && !input.allowCardSpenderOverride && input.spender?.userId != payment.owner?.userId) {
                    return@withWriteTransaction AppResult.Failure(AppError.Conflict)
                }
                val expense = input.toExpense(id, payment, expectedRevision + 1)
                val row = cipher.sealExpense(expense.toEntity())
                val changed = dao.update(row.id, expectedRevision, row.amount, row.dateEpochDay,
                    row.merchant, row.category, row.paymentType, row.cardId, row.cardName, row.cardIssuer, row.memo, row.spenderId, row.spenderName, row.spenderEmoji, row.tags, row.cardOwnerSnapshot)
                if (changed == 1) AppResult.Success(expense) else AppResult.Failure(AppError.Conflict)
            }
        }
    }

    override suspend fun deleteExpense(id: String,
        scope: com.woorisseum.core.domain.transaction.finance.FinanceScope, expectedRevision: Long, requestId: String): AppResult<Unit> {
        if (scope != com.woorisseum.core.domain.transaction.finance.FinanceScope.Personal || id.isBlank() || expectedRevision < 0) {
            return AppResult.Failure(AppError.InvalidInput)
        }
        return storageResult {
            database.withWriteTransaction {
                val original = dao.findById(id) ?: return@withWriteTransaction AppResult.Success(Unit)
                if (original.householdId != null) return@withWriteTransaction AppResult.Failure(AppError.InvalidInput)
                if (original.revision != expectedRevision) return@withWriteTransaction AppResult.Failure(AppError.Conflict)
                if (dao.deletePersonal(id, expectedRevision) == 1) AppResult.Success(Unit) else AppResult.Failure(AppError.Conflict)
            }
        }
    }

    override suspend fun setExpenseTags(id: String, scope: com.woorisseum.core.domain.transaction.finance.FinanceScope,
        tags: Set<com.woorisseum.core.domain.transaction.model.ExpenseTag>, expectedRevision: Long, requestId: String): AppResult<Expense> {
        if (scope != com.woorisseum.core.domain.transaction.finance.FinanceScope.Personal || expectedRevision < 0 || expectedRevision == Long.MAX_VALUE) return AppResult.Failure(AppError.InvalidInput)
        return storageResult { database.withWriteTransaction {
            val original = dao.findById(id)?.takeIf { it.householdId == null }?.let { cipher.openExpense(it).toDomain() }
                ?: return@withWriteTransaction AppResult.Failure(AppError.NotFound)
            if (original.revision != expectedRevision) return@withWriteTransaction AppResult.Failure(AppError.Conflict)
            if (dao.setPersonalTags(id,tags.toStorageTags(),expectedRevision) != 1) return@withWriteTransaction AppResult.Failure(AppError.Conflict)
            AppResult.Success(original.copy(tags = tags.toSet(),revision = expectedRevision+1))
        } }
    }

    override fun observeExpenses(month: YearMonth): Flow<AppResult<List<Expense>>> =
        observeExpenses(ExpenseSearch(month = month))

    override fun observeExpenses(search: ExpenseSearch): Flow<AppResult<List<Expense>>> {
        val start = search.start
        val end = search.endInclusive
        if (start != null && end != null && start > end) {
            return flowOf(AppResult.Failure(AppError.InvalidInput))
        }
        // 날짜 객체에 다음 날을 더하지 않아 표현 가능한 마지막 날도 안전하게 포함한다.
        val lower = maxOf(start?.toEpochDays() ?: Long.MIN_VALUE,
            search.month?.firstDay?.toEpochDays() ?: Long.MIN_VALUE)
        val upper = minOf(end?.toEpochDays()?.plus(1) ?: Long.MAX_VALUE,
            search.month?.lastDay?.toEpochDays()?.plus(1) ?: Long.MAX_VALUE)
        if (lower >= upper) return flowOf(AppResult.Success(emptyList()))
        return dao.observeExpenses(lower, upper)
            .map<List<ExpenseEntity>, AppResult<List<Expense>>> { rows ->
                // Unicode·검색 기호 처리를 SQLite LIKE 대신 기존 domain 계약과 일치시킨다.
                AppResult.Success(rows.map { cipher.openExpense(it).toDomain() }.filter(search::matches))
            }
            .distinctUntilChanged()
            .catch { error ->
                if (error is SQLiteException || error is InvalidExpenseRecord || error is LocalCryptoException) {
                    emit(AppResult.Failure(AppError.Storage))
                } else throw error
            }
    }

    /** 같은 카드는 당시 정보를 유지하고, 다른 카드는 현재 등록 정보에서 선택한다. */
    private suspend fun resolvePayment(requested: PaymentMethod, original: PaymentMethod? = null): PaymentMethod? {
        if (requested !is PaymentMethod.Card) return requested
        if (original is PaymentMethod.Card && requested.cardId == original.cardId) return original
        val card = database.cardDao().findById(requested.cardId)?.takeIf { it.householdId == null }?.let { cipher.openCard(it).toDomain() } ?: return null
        return PaymentMethod.Card(card.id, card.alias, card.issuer, card.owner)
    }
}

private fun NewExpense.isValid(): Boolean {
    val payment = paymentMethod
    return (spender?.userId?.isNotBlank() != false) && isValidExpenseAmount(amount) && (payment !is PaymentMethod.Card || payment.cardId.isNotBlank())
}

private fun NewExpense.toExpense(id: String, payment: PaymentMethod, revision: Long) = Expense(
    id = id, amount = amount, date = date,
    merchant = merchant?.trim()?.takeIf { it.isNotEmpty() }, category = category,
    paymentMethod = payment, memo = memo?.trim()?.takeIf { it.isNotEmpty() }, revision = revision, spender = if (allowCardSpenderOverride) spender else payment.spenderFor(spender), tags = tags.toSet(),
)

/** 예상 가능한 DB 오류만 변환하며 취소·프로그래밍 오류는 전파한다. */
private suspend fun <T> storageResult(block: suspend () -> AppResult<T>): AppResult<T> = try {
    block()
} catch (_: LocalCryptoException) {
    AppResult.Failure(AppError.Storage)
} catch (_: SQLiteException) {
    AppResult.Failure(AppError.Storage)
} catch (_: InvalidCardRecord) {
    AppResult.Failure(AppError.Storage)
} catch (_: InvalidExpenseRecord) {
    AppResult.Failure(AppError.Storage)
}

private class BatchWriteConflict : Exception()
