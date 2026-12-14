package com.woorisseum.core.data.transaction.card

import com.woorisseum.core.data.local.CardEntity
import com.woorisseum.core.data.household.toCode
import com.woorisseum.core.domain.household.ProfileEmoji
import com.woorisseum.core.domain.transaction.card.CardKind
import com.woorisseum.core.domain.transaction.card.RegisteredCard
import com.woorisseum.core.domain.transaction.model.ExpenseSpender

internal fun CardEntity.toDomain(): RegisteredCard {
    if (ownerId == null && (ownerName != null || ownerEmoji != null)) throw InvalidCardRecord()
    val owner = ownerId?.let { id ->
        if (id.isBlank()) throw InvalidCardRecord()
        val emoji = ownerEmoji?.let { code ->
            ProfileEmoji.entries.firstOrNull { it.toCode() == code } ?: throw InvalidCardRecord()
        }
        ExpenseSpender(id, ownerName, emoji)
    }
    val type = when (kind) {
        null -> null
        "CREDIT" -> CardKind.CREDIT
        "DEBIT" -> CardKind.DEBIT
        else -> throw InvalidCardRecord()
    }
    if (lastFour != null && !Regex("[0-9]{4}").matches(lastFour)) throw InvalidCardRecord()
    return RegisteredCard(id, alias, issuer, owner, type,
        householdId?.let { com.woorisseum.core.domain.transaction.finance.FinanceScope.Shared(it) } ?: com.woorisseum.core.domain.transaction.finance.FinanceScope.Personal, revision, lastFour)
}

internal fun RegisteredCard.toEntity() = CardEntity(lastFour = lastFour, id = id, alias = alias, issuer = issuer,
    ownerId = owner?.userId, ownerName = owner?.name, ownerEmoji = owner?.emoji?.toCode(),
    householdId = (scope as? com.woorisseum.core.domain.transaction.finance.FinanceScope.Shared)?.householdId, revision = revision,
    kind = when (kind) { CardKind.CREDIT -> "CREDIT"; CardKind.DEBIT -> "DEBIT"; null -> null })

internal class InvalidCardRecord : IllegalStateException()
