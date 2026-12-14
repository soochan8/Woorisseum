package com.woorisseum.core.data.transaction

import com.woorisseum.core.data.local.ExpenseEntity
import com.woorisseum.core.domain.transaction.model.Expense
import com.woorisseum.core.domain.transaction.model.ExpenseCategory
import com.woorisseum.core.domain.transaction.model.PaymentMethod
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*
import com.woorisseum.core.domain.transaction.model.ExpenseSpender
import com.woorisseum.core.domain.household.ProfileEmoji

/** enum 순서·표시명과 독립적인 저장 코드를 사용한다. */
internal fun ExpenseCategory.toStorageCode(): String = when (this) {
    ExpenseCategory.FIXED -> "FIXED"
    ExpenseCategory.VARIABLE -> "VARIABLE"
    ExpenseCategory.IMPULSE -> "IMPULSE"
}

internal fun Expense.toEntity(): ExpenseEntity {
    val card = paymentMethod as? PaymentMethod.Card
    return ExpenseEntity(
        id = id, amount = amount, dateEpochDay = date.toEpochDays(), merchant = merchant,
        category = category.toStorageCode(),
        paymentType = when (paymentMethod) {
            PaymentMethod.Cash -> "CASH"
            PaymentMethod.BankTransfer -> "BANK_TRANSFER"
            is PaymentMethod.Card -> "CARD"
        },
        cardOwnerSnapshot = card?.let { encodeCardOwner(it.owner) },
        cardId = card?.cardId, cardName = card?.name, cardIssuer = card?.issuer,
        memo = memo, revision = revision, tags = tags.toStorageTags(),
        householdId = (scope as? com.woorisseum.core.domain.transaction.finance.FinanceScope.Shared)?.householdId,
        spenderId = spender?.userId, spenderName = spender?.name, spenderEmoji = spender?.emoji?.toExpenseStorageCode(),
    )
}

/** 알 수 없는 저장 코드는 다른 결제수단으로 바꾸지 않고 조회 실패로 처리한다. */
internal fun ExpenseEntity.toDomain(): Expense {
    val category = when (category) {
        "FIXED" -> ExpenseCategory.FIXED
        "VARIABLE" -> ExpenseCategory.VARIABLE
        "IMPULSE" -> ExpenseCategory.IMPULSE
        else -> throw InvalidExpenseRecord()
    }
    val paymentMethod = when (paymentType) {
        "CASH" -> PaymentMethod.Cash
        "BANK_TRANSFER" -> PaymentMethod.BankTransfer
        "CARD" -> PaymentMethod.Card(
            cardId = cardId ?: throw InvalidExpenseRecord(),
            name = cardName ?: throw InvalidExpenseRecord(),
            issuer = cardIssuer ?: throw InvalidExpenseRecord(),
        )
        else -> throw InvalidExpenseRecord()
    }
    val date = try { LocalDate.fromEpochDays(dateEpochDay) }
        catch (_: IllegalArgumentException) { throw InvalidExpenseRecord() }
    if (spenderId == null && (spenderName != null || spenderEmoji != null)) throw InvalidExpenseRecord()
    val spender = spenderId?.let { id ->
        if (id.isBlank()) throw InvalidExpenseRecord()
        val emoji = spenderEmoji?.let { code ->
            ProfileEmoji.entries.firstOrNull { it.toExpenseStorageCode() == code } ?: throw InvalidExpenseRecord()
        }
        ExpenseSpender(id, spenderName, emoji)
    }
    val payment = (paymentMethod as? PaymentMethod.Card)?.copy(owner = if (cardOwnerSnapshot == null) spender else decodeCardOwner(cardOwnerSnapshot)) ?: paymentMethod
    return Expense(id, amount, date, merchant, category, payment, memo, revision, spender, householdId?.let { com.woorisseum.core.domain.transaction.finance.FinanceScope.Shared(it) } ?: com.woorisseum.core.domain.transaction.finance.FinanceScope.Personal, tags.toDomainTags())
}

/** 저장 형식을 도메인 타입으로 복원할 수 없을 때 쓰는 data 내부 오류다. */
internal class InvalidExpenseRecord : IllegalStateException()

/** 저장 코드는 enum 이름을 바꿔도 유지한다. */
private fun ProfileEmoji.toExpenseStorageCode(): String = when (this) {
    ProfileEmoji.Cat -> "Cat"
    ProfileEmoji.Dog -> "Dog"
    ProfileEmoji.Rabbit -> "Rabbit"
    ProfileEmoji.Bear -> "Bear"
    ProfileEmoji.Fox -> "Fox"
    ProfileEmoji.Panda -> "Panda"
    ProfileEmoji.Frog -> "Frog"
    ProfileEmoji.Penguin -> "Penguin"
}

internal fun Set<com.woorisseum.core.domain.transaction.model.ExpenseTag>.toStorageTags(): String =
    map { it.name }.sorted().joinToString(",")
private fun String.toDomainTags(): Set<com.woorisseum.core.domain.transaction.model.ExpenseTag> {
    if (isEmpty()) return emptySet()
    val values = split(",").map { code ->
        com.woorisseum.core.domain.transaction.model.ExpenseTag.entries.firstOrNull { it.name == code } ?: throw InvalidExpenseRecord()
    }
    if (values.distinct().size != values.size) throw InvalidExpenseRecord()
    return values.toSet()
}

private fun encodeCardOwner(owner: ExpenseSpender?): String = if (owner == null) "null" else buildJsonObject {
    put("id", owner.userId); put("name", owner.name?.let(::JsonPrimitive) ?: JsonNull)
    put("emoji", owner.emoji?.toExpenseStorageCode()?.let(::JsonPrimitive) ?: JsonNull)
}.toString()
private fun decodeCardOwner(value: String): ExpenseSpender? {
    val raw = try { Json.parseToJsonElement(value) } catch (_: kotlinx.serialization.SerializationException) { throw InvalidExpenseRecord() }
    if (raw == JsonNull) return null
    val row = raw as? JsonObject ?: throw InvalidExpenseRecord()
    fun text(key: String): String? {
        val element = row[key] ?: throw InvalidExpenseRecord()
        if (element == JsonNull) return null
        return (element as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw InvalidExpenseRecord()
    }
    val id = text("id")?.takeIf { it.isNotBlank() } ?: throw InvalidExpenseRecord()
    val code = text("emoji")
    val emoji = code?.let { ProfileEmoji.entries.firstOrNull { emoji -> emoji.toExpenseStorageCode() == it } ?: throw InvalidExpenseRecord() }
    return ExpenseSpender(id, text("name"), emoji)
}
