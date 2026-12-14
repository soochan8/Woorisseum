package com.woorisseum.core.data.transaction.card
import com.woorisseum.core.data.security.*
import androidx.sqlite.SQLiteException
import com.woorisseum.core.data.local.CardDao
import com.woorisseum.core.data.local.CardEntity
import com.woorisseum.core.domain.common.AppError
import com.woorisseum.core.domain.common.AppResult
import com.woorisseum.core.domain.transaction.card.CardKind
import com.woorisseum.core.domain.transaction.model.ExpenseSpender
import com.woorisseum.core.domain.transaction.card.CardRepository
import com.woorisseum.core.domain.transaction.card.RegisteredCard
import com.woorisseum.core.domain.transaction.finance.FinanceScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.uuid.Uuid

/** DB를 카드 목록의 원본으로 사용하고 저장 확정 후에만 성공을 반환한다. */
internal class LocalCardRepository(private val dao: CardDao,
    private val materials: com.woorisseum.core.data.transaction.card.material.LocalCardMaterialRepository, private val cipher: LocalFieldCipher) : CardRepository {
    override fun observeCards(): Flow<AppResult<List<RegisteredCard>>> = dao.observeCards()
        .map<List<CardEntity>, AppResult<List<RegisteredCard>>> { rows ->
            AppResult.Success(rows.map { cipher.openCard(it).toDomain() })
        }
        .distinctUntilChanged()
        .catch { error ->
            if (error is SQLiteException || error is InvalidCardRecord || error is LocalCryptoException) emit(AppResult.Failure(AppError.Storage)) else throw error
        }

    override suspend fun addCard(alias: String, issuer: String, owner: ExpenseSpender?, kind: CardKind?, scope: FinanceScope, requestId: String?, lastFour: String?): AppResult<RegisteredCard> {
        validate(alias, issuer)
        if (lastFour != null && !Regex("[0-9]{4}").matches(lastFour)) return AppResult.Failure(AppError.InvalidInput)
        if (owner?.userId?.isBlank() == true) return AppResult.Failure(AppError.InvalidInput)
        val card = RegisteredCard(Uuid.random().toString(), alias, issuer, owner, kind, lastFour = lastFour)
        return try {
            dao.insert(cipher.sealCard(card.toEntity()))
            AppResult.Success(card)
        } catch (_: LocalCryptoException) {
            AppResult.Failure(AppError.Storage)
        } catch (_: SQLiteException) {
            AppResult.Failure(AppError.Storage)
        }
    }

    override suspend fun updateCard(id: String, alias: String, issuer: String, owner: ExpenseSpender?, kind: CardKind?, scope: FinanceScope, requestId: String?, expectedRevision: Long?, lastFour: String?): AppResult<RegisteredCard> {
        validate(alias, issuer)
        if (lastFour != null && !Regex("[0-9]{4}").matches(lastFour)) return AppResult.Failure(AppError.InvalidInput)
        if (owner?.userId?.isBlank() == true) return AppResult.Failure(AppError.InvalidInput)
        return try {
            val card = RegisteredCard(id, alias, issuer, owner, kind, lastFour = lastFour)
            val row = cipher.sealCard(card.toEntity())
            if (dao.update(id, row.alias, issuer, row.ownerId, row.ownerName, row.ownerEmoji, row.kind, row.lastFour) == 1) AppResult.Success(card)
            else AppResult.Failure(AppError.Storage)
        } catch (_: LocalCryptoException) {
            AppResult.Failure(AppError.Storage)
        } catch (_: SQLiteException) {
            AppResult.Failure(AppError.Storage)
        }
    }

    override suspend fun deleteCard(id: String, scope: FinanceScope, requestId: String?, expectedRevision: Long?): AppResult<Unit> = try {
        dao.delete(id)
        materials.cleanupDeletedCard(id)
        AppResult.Success(Unit)
    } catch (_: LocalCryptoException) {
            AppResult.Failure(AppError.Storage)
        } catch (_: SQLiteException) {
        AppResult.Failure(AppError.Storage)
    }

    private fun validate(alias: String, issuer: String) {
        require(alias.isNotBlank() && alias == alias.trim())
        require(issuer.isNotBlank() && issuer == issuer.trim())
    }
}
