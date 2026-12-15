package com.woorisseum.core.domain.shopping

import kotlin.time.Instant
import com.woorisseum.core.domain.shopping.receipt.isValid

/** 장보기를 마친 시점의 구매 항목이다. 현재 목록의 후속 변경과 독립적인 기록이다. */
data class ShoppingTrip(
    val id: String,
    val completedAt: Instant,
    val items: List<ShoppingItem>,
    val categoryNames: Map<ShoppingCategory, String> = emptyMap(),
    val title: String? = null,
    /** 구매 스냅샷과 독립적인 제목 버전이다. 미지정 기존 기록은 0이다. */
    val revision: Long = 0,
    val receipt: com.woorisseum.core.domain.shopping.receipt.ShoppingReceipt? = null,
    val receiptRevision: Long = 0,
) {
    /** 영수증 보완본이 있으면 이를 표시하되 원본 구매 스냅샷은 items에 보존한다. */
    val recordedItems: List<ShoppingItem> get() = receipt?.items?.map { it.asShoppingItem() } ?: items
    val recordedCategoryNames: Map<ShoppingCategory, String> get() = receipt?.items?.mapNotNull {
        it.categoryId?.let { id -> ShoppingCategory(id) to requireNotNull(it.categoryName) }
    }?.toMap() ?: categoryNames

    init {
        require(id.isNotBlank())
        require(if (receipt == null) receiptRevision == 0L else receiptRevision > 0 && receipt.isValid())
        require(revision >= 0 && ShoppingText.valid(title) && ShoppingText.optional(title) == title)
        require(items.isNotEmpty() && items.all { it.purchased })
        require(items.map { it.id }.distinct().size == items.size)
    }
}

data class ShoppingCompletion(val trip: ShoppingTrip, val remainingItems: List<ShoppingItem>)

/** 확인한 대상 중 아직 구매 완료인 항목만 옮긴다. 새로 체크된 항목과 미구매 항목은 남긴다. */
fun completeShopping(
    items: List<ShoppingItem>,
    confirmedIds: Set<String>,
    tripId: String,
    completedAt: Instant,
    categoryNames: Map<ShoppingCategory, String> = emptyMap(),
): ShoppingCompletion? {
    val (completed, remaining) = items.partition { it.purchased && it.id in confirmedIds }
    if (completed.isEmpty()) return null
    return ShoppingCompletion(ShoppingTrip(tripId, completedAt, completed,
        categoryNames.filterKeys { category -> completed.any { it.category == category } }), remaining)
}

/** 날짜·ID를 함께 사용해 같은 시각의 기록도 빠뜨리지 않고 조회한다. */
data class ShoppingHistoryCursor(val completedAt: Instant, val id: String)
data class ShoppingHistoryPage(val trips: List<ShoppingTrip>, val next: ShoppingHistoryCursor?)
