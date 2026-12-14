package com.woorisseum.core.data.transaction.card

import com.woorisseum.core.domain.common.AppError
import com.woorisseum.core.domain.common.AppResult
import com.woorisseum.core.domain.transaction.card.CardKind
import com.woorisseum.core.domain.transaction.model.ExpenseSpender
import com.woorisseum.core.domain.transaction.card.CardRepository
import com.woorisseum.core.domain.transaction.card.RegisteredCard
import com.woorisseum.core.domain.transaction.finance.FinanceScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** IDE Preview 전용 카드 목록이다. 운영 앱은 LocalCardRepository를 사용한다. */
internal class InMemoryCardRepository : CardRepository {
    private val cards = MutableStateFlow<List<RegisteredCard>>(emptyList())
    private val mutex = Mutex()
    private var nextId = 1L

    override fun observeCards() = cards.map { AppResult.Success(it) }

    override suspend fun addCard(alias: String, issuer: String, owner: ExpenseSpender?, kind: CardKind?, scope: FinanceScope, requestId: String?, lastFour: String?): AppResult<RegisteredCard> = mutex.withLock {
        require(lastFour == null || Regex("[0-9]{4}").matches(lastFour))
        require(alias.isNotBlank() && alias == alias.trim())
        require(issuer.isNotBlank() && issuer == issuer.trim())
        val card = RegisteredCard("card-${nextId++}", alias, issuer, owner, kind)
        cards.value = cards.value + card
        AppResult.Success(card)
    }

    override suspend fun updateCard(id: String, alias: String, issuer: String, owner: ExpenseSpender?, kind: CardKind?, scope: FinanceScope, requestId: String?, expectedRevision: Long?, lastFour: String?): AppResult<RegisteredCard> = mutex.withLock {
        require(lastFour == null || Regex("[0-9]{4}").matches(lastFour))
        require(alias.isNotBlank() && alias == alias.trim())
        require(issuer.isNotBlank() && issuer == issuer.trim())
        if (cards.value.none { it.id == id }) return@withLock AppResult.Failure(AppError.Storage)
        val card = RegisteredCard(id, alias, issuer, owner, kind, lastFour = lastFour)
        cards.value = cards.value.map { if (it.id == id) card else it }
        AppResult.Success(card)
    }
    override suspend fun deleteCard(id: String, scope: FinanceScope, requestId: String?, expectedRevision: Long?): AppResult<Unit> = mutex.withLock {
        cards.value = cards.value.filterNot { it.id == id }
        AppResult.Success(Unit)
    }

}
