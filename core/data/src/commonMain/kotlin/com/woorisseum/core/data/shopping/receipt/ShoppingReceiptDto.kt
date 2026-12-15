package com.woorisseum.core.data.shopping.receipt

import com.woorisseum.core.domain.shopping.receipt.*
import com.woorisseum.core.data.shopping.checkShoppingResponse
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 암호화 저장·RPC의 형식은 data에 두고 도메인에는 노출하지 않는다. */
@Serializable
internal data class ShoppingReceiptDto(val merchant: String?, val purchasedOn: String, val total: Long?, val items: List<ReceiptItemDto>)
@Serializable
internal data class ReceiptItemDto(val id: String, val name: String, val amount: Long?, val quantity: String?, val memo: String?,
    val categoryId: String?, val categoryName: String?)
internal fun ShoppingReceipt.toDto() = ShoppingReceiptDto(merchant, purchasedOn.toString(), total,
    items.map { ReceiptItemDto(it.id, it.name, it.amount, it.quantity, it.memo, it.categoryId, it.categoryName) })
internal fun ShoppingReceiptDto.toDomain(): ShoppingReceipt {
    val date = try { LocalDate.parse(purchasedOn) } catch (_: IllegalArgumentException) { throw com.woorisseum.core.data.shopping.InvalidShoppingResponse() }
    val receipt = ShoppingReceipt(merchant, date, total, items.map { ShoppingReceiptItem(it.id, it.name, it.amount, it.quantity, it.memo, it.categoryId, it.categoryName) })
    checkShoppingResponse(receipt.isValid())
    return receipt
}
internal val receiptJson = Json { ignoreUnknownKeys = true; explicitNulls = true }
