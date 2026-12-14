package com.woorisseum.core.data.transaction.finance

import com.woorisseum.core.data.household.toCode
import com.woorisseum.core.domain.household.ProfileEmoji
import com.woorisseum.core.domain.transaction.card.*
import com.woorisseum.core.domain.transaction.finance.FinanceScope
import com.woorisseum.core.domain.transaction.model.*
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*
import kotlin.uuid.Uuid

private fun JsonObject.remoteId(): String = text("id").also {
    try { Uuid.parse(it) } catch (_: IllegalArgumentException) { throw InvalidFinanceResponse() }
}
private fun JsonObject.person(key: String): ExpenseSpender? {
    val raw = get(key)?.takeUnless { it == JsonNull } ?: return null
    val p = raw as? JsonObject ?: throw InvalidFinanceResponse()
    val id = p.text("user_id"); financeCheck(id.isNotBlank())
    val code = p.optionalText("emoji")
    val emoji = code?.let { c -> ProfileEmoji.entries.firstOrNull { it.toCode() == c } ?: throw InvalidFinanceResponse() }
    return ExpenseSpender(id,p.optionalText("name"),emoji)
}
internal fun JsonObject.toFinanceCard(userId: String, scope: FinanceScope.Shared): RegisteredCard {
    val kind = when (optionalText("kind")) { "CREDIT" -> CardKind.CREDIT; "DEBIT" -> CardKind.DEBIT; null -> null; else -> throw InvalidFinanceResponse() }
    val alias = text("alias"); val issuer = text("issuer"); val version = number("revision")
    financeCheck(alias.isNotBlank() && issuer.isNotBlank() && version > 0)
    return RegisteredCard(financeId(userId,scope.householdId,remoteId()),alias,issuer,person("owner"),kind,scope,version, optionalText("last_four")?.also { financeCheck(Regex("[0-9]{4}").matches(it)) })
}
internal fun JsonObject.toFinanceExpense(userId: String, scope: FinanceScope.Shared): Expense {
    val amount = number("amount"); val version = number("revision"); financeCheck(amount > 0 && version > 0)
    val category = when (text("category")) { "FIXED" -> ExpenseCategory.FIXED; "VARIABLE" -> ExpenseCategory.VARIABLE; "IMPULSE" -> ExpenseCategory.IMPULSE; else -> throw InvalidFinanceResponse() }
    val spender = person("spender")
    val payment = when (text("payment_type")) {
        "CASH" -> PaymentMethod.Cash
        "BANK_TRANSFER" -> PaymentMethod.BankTransfer
        "CARD" -> {
            val card = get("card") as? JsonObject ?: throw InvalidFinanceResponse()
            PaymentMethod.Card(financeId(userId,scope.householdId,text("card_id")),card.text("alias"),card.text("issuer"),if ("owner" in card) card.person("owner") else spender)
        }
        else -> throw InvalidFinanceResponse()
    }
    val date = try { LocalDate.parse(text("date")) } catch (_: IllegalArgumentException) { throw InvalidFinanceResponse() }
    return Expense(financeId(userId,scope.householdId,remoteId()),amount,date,optionalText("merchant"),category,payment,
        optionalText("memo"),version,spender,scope,financeTags())
}

internal fun NewExpense.financeInput(id: String, userId: String, scope: FinanceScope.Shared, version: Long? = null) = buildJsonObject {
    if (allowCardSpenderOverride) put("allow_card_spender_override", true)
    put("tags",JsonArray(tags.map { JsonPrimitive(it.name) }.sortedBy { it.content }))
    put("id",id); put("amount",amount.toString());put("date",date.toString());put("category",category.name)
    put("merchant",merchant?.trim()?.takeIf(String::isNotEmpty)?.let(::JsonPrimitive) ?: JsonNull)
    put("memo",memo?.trim()?.takeIf(String::isNotEmpty)?.let(::JsonPrimitive) ?: JsonNull)
    put("spender_id",spender?.userId?.let(::JsonPrimitive) ?: JsonNull)
    put("payment_type",when(paymentMethod) { PaymentMethod.Cash -> "CASH"; PaymentMethod.BankTransfer -> "BANK_TRANSFER"; is PaymentMethod.Card -> "CARD" })
    val card = paymentMethod as? PaymentMethod.Card
    put("card_id",card?.let { JsonPrimitive(serverId(it.cardId,userId,scope)) } ?: JsonNull)
    version?.let { put("expected_revision",it.toString()) }
}

private fun JsonObject.financeTags(): Set<ExpenseTag> {
    val raw = get("tags") ?: return emptySet() // 이전 서버 응답·영수증은 무태그로 복원한다.
    val array = raw as? JsonArray ?: throw InvalidFinanceResponse()
    val values = array.map { item ->
        val code = (item as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw InvalidFinanceResponse()
        ExpenseTag.entries.firstOrNull { it.name == code } ?: throw InvalidFinanceResponse()
    }
    financeCheck(values.distinct().size == values.size)
    return values.toSet()
}

internal fun expenseBatchInput(targets: List<ExpenseBatchTarget>, patch: ExpenseBatchPatch,
    user: String, scope: FinanceScope.Shared) = buildJsonObject {
    put("targets",JsonArray(targets.map { target -> buildJsonObject {
        put("id",serverId(target.id,user,scope));put("expected_revision",target.revision.toString())
    } }))
    put("patch",buildJsonObject {
        patch.spender?.let { put("spender_id",it.userId) }
        patch.date?.let { put("date",it.toString()) };patch.category?.let { put("category",it.name) }
        patch.paymentMethod?.let { payment ->
            put("payment_type",when(payment) { PaymentMethod.Cash->"CASH";PaymentMethod.BankTransfer->"BANK_TRANSFER";is PaymentMethod.Card->"CARD" })
            if(payment is PaymentMethod.Card) put("card_id",serverId(payment.cardId,user,scope))
        }
        put("add_tags",JsonArray(patch.addTags.sortedBy { it.name }.map { JsonPrimitive(it.name) }))
        put("remove_tags",JsonArray(patch.removeTags.sortedBy { it.name }.map { JsonPrimitive(it.name) }))
    })
}
