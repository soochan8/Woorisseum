package com.woorisseum.core.domain.shopping.receipt

import com.woorisseum.core.domain.common.AppResult
import com.woorisseum.core.domain.shopping.ShoppingText
import com.woorisseum.core.domain.shopping.ShoppingItem
import com.woorisseum.core.domain.shopping.ShoppingCategory
import kotlinx.datetime.LocalDate

object ShoppingReceiptLimits {
    const val ITEMS = 100
    const val PHOTOS = 5
    const val MONEY = 999_999_999_999L
}

/** 원문·카드번호·사진 없이 사용자가 확인한 구매 정보만 보관한다. 금액은 원화 정수다. */
data class ShoppingReceiptItem(val id: String, val name: String, val amount: Long? = null,
    val quantity: String? = null, val memo: String? = null, val categoryId: String? = null, val categoryName: String? = null) {
    fun asShoppingItem() = ShoppingItem(id, name, quantity, memo, true, categoryId?.let(::ShoppingCategory))
}

data class ShoppingReceipt(val merchant: String?, val purchasedOn: LocalDate, val total: Long?, val items: List<ShoppingReceiptItem>) {
    val itemTotal: Long? get() = if (items.all { it.amount != null }) items.sumOf { it.amount ?: 0 } else null
}

/** 기존 구매 스냅샷을 덮어쓰지 않고 영수증 보완본을 별도로 버전 관리한다. */
data class SaveShoppingReceipt(val tripId: String, val createTrip: Boolean, val expectedRevision: Long, val receipt: ShoppingReceipt,
    /** 공동 저장의 응답 유실·재접속 후에도 유지할 동일 요청 식별자다. */
    val requestId: String)
data class RecognizedReceiptItem(val name: String, val amount: Long?)
data class ShoppingReceiptAnalysis(val merchant: String?, val purchasedOn: LocalDate?, val total: Long?,
    val items: List<RecognizedReceiptItem>, val truncated: Boolean = false)
interface ShoppingReceiptRecognizer {
    /** 기기 안에서만 읽는다. 인식값은 저장 확정값이 아니며 사용자가 검토한다. */
    suspend fun analyze(jpeg: ByteArray): AppResult<ShoppingReceiptAnalysis>
}

fun ShoppingReceipt.isValid(): Boolean = ShoppingText.valid(merchant) && ShoppingText.optional(merchant) == merchant &&
    purchasedOn.year in 1900..9999 && (total == null || total in 0..ShoppingReceiptLimits.MONEY) &&
    items.size in 1..ShoppingReceiptLimits.ITEMS && items.map { it.id }.distinct().size == items.size && items.all {
        it.id.isNotBlank() && ShoppingText.valid(it.name, true) && ShoppingText.normalize(it.name) == it.name &&
            ShoppingText.valid(it.quantity) && ShoppingText.optional(it.quantity) == it.quantity &&
            ShoppingText.valid(it.memo) && ShoppingText.optional(it.memo) == it.memo &&
            (it.amount == null || it.amount in 0..ShoppingReceiptLimits.MONEY) &&
            ((it.categoryId == null) == (it.categoryName == null)) && ShoppingText.valid(it.categoryName, it.categoryId != null) && ShoppingText.optional(it.categoryName) == it.categoryName
    } && items.filter { it.categoryId != null }.groupBy { it.categoryId }.values.all { group -> group.map { it.categoryName }.distinct().size == 1 }
