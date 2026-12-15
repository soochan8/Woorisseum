package com.woorisseum.core.data.shopping

import com.woorisseum.core.domain.shopping.*
import kotlin.time.Instant
import com.woorisseum.core.data.shopping.receipt.toDomain

internal class InvalidShoppingResponse : Exception("Invalid shopping response")
internal fun checkShoppingResponse(valid: Boolean) { if (!valid) throw InvalidShoppingResponse() }
internal fun String.isShoppingUuid(): Boolean = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}").matches(this)
internal data class RemoteShoppingList(val list: ShoppingList, val initialized: Boolean, val revision: Long)

/** 값 변환과 응답 무결성만 담당한다. 조회·상태 변경은 수행하지 않는다. */
internal fun ShoppingSnapshotDto.toDomain(scope: ShoppingScope.Shared): RemoteShoppingList {
    checkShoppingResponse(householdId == scope.householdId && householdId.isShoppingUuid() && revision >= 0)
    checkShoppingResponse((!initialized || revision > 0) && tripCount >= 0 && historyRevision >= 0)
    val categories = categories.map {
        checkShoppingResponse(it.householdId == householdId && it.id.isShoppingUuid() && it.deletedAt == null &&
            it.position >= 0 && it.contentRevision > 0 && it.revision >= it.contentRevision &&
            ShoppingText.valid(it.name, true) && ShoppingText.normalize(it.name) == it.name && it.name.trim() == it.name)
        ShoppingCategoryDefinition(ShoppingCategory(it.id), it.name, it.contentRevision)
    }
    val categoryIds = categories.map { it.category.id }.toSet()
    val items = items.map {
        checkShoppingResponse(it.householdId == householdId && it.id.isShoppingUuid() && it.deletedAt == null &&
            it.contentRevision > 0 && it.purchaseRevision > 0 && it.revision >= maxOf(it.contentRevision, it.purchaseRevision) &&
            ShoppingText.valid(it.name, true) && it.name == ShoppingText.normalize(it.name) && it.name.trim() == it.name &&
            ShoppingText.valid(it.quantity) && ShoppingText.optional(it.quantity) == it.quantity &&
            ShoppingText.valid(it.memo) && ShoppingText.optional(it.memo) == it.memo &&
            (it.categoryId == null || it.categoryId in categoryIds))
        ShoppingItem(it.id, it.name, it.quantity, it.memo, it.purchased, it.categoryId?.let(::ShoppingCategory),
            it.contentRevision, it.purchaseRevision, it.revision)
    }
    checkShoppingResponse(categoryIds.size == categories.size && items.map { it.id }.toSet().size == items.size &&
        items.map { it.name }.toSet().size == items.size)
    checkShoppingResponse(revision != 0L || (!initialized && categories.isEmpty() && items.isEmpty()))
    return RemoteShoppingList(ShoppingList(categories, items, scope, canFinish = completionAvailable, tripCount = tripCount, historyRevision = historyRevision), initialized, revision)
}


internal fun ShoppingHistoryDto.toDomain(scope: ShoppingScope.Shared, before: ShoppingHistoryCursor?, limit: Int): ShoppingHistoryPage {
    checkShoppingResponse(householdId == scope.householdId && trips.size <= limit && (!hasMore || trips.size == limit))
    val trips = trips.map { trip ->
        checkShoppingResponse(trip.id.isShoppingUuid() && trip.items.isNotEmpty() && trip.items.map { it.id }.distinct().size == trip.items.size)
        val time = try { Instant.parse(trip.completedAt) } catch (_: IllegalArgumentException) { throw InvalidShoppingResponse() }
        val categories = mutableMapOf<ShoppingCategory, String>()
        val items = trip.items.map { item ->
            checkShoppingResponse(item.householdId == householdId && item.tripId == trip.id && item.id.isShoppingUuid() && item.position >= 0 &&
                ShoppingText.valid(item.name, true) && item.name == ShoppingText.normalize(item.name) &&
                ShoppingText.valid(item.quantity) && ShoppingText.optional(item.quantity) == item.quantity &&
                ShoppingText.valid(item.memo) && ShoppingText.optional(item.memo) == item.memo &&
                ((item.categoryId == null) == (item.categoryName == null)))
            item.categoryId?.let { id ->
                val name = item.categoryName ?: throw InvalidShoppingResponse()
                checkShoppingResponse(id.isShoppingUuid() && ShoppingText.valid(name, true))
                val key = ShoppingCategory(id)
                checkShoppingResponse(categories[key] == null || categories[key] == name)
                categories[key] = name
            }
            ShoppingItem(item.id, item.name, item.quantity, item.memo, true, item.categoryId?.let(::ShoppingCategory))
        }
        checkShoppingResponse(ShoppingText.valid(trip.title) && ShoppingText.optional(trip.title)==trip.title && trip.revision>=0)
        checkShoppingResponse(if (trip.receipt == null) trip.receiptRevision == 0L else trip.receiptRevision > 0)
        ShoppingTrip(trip.id, time, items, categories, trip.title, trip.revision, trip.receipt?.toDomain(), trip.receiptRevision)
    }
    fun earlier(a: ShoppingHistoryCursor, b: ShoppingHistoryCursor) = a.completedAt < b.completedAt || (a.completedAt == b.completedAt && a.id < b.id)
    val cursors = trips.map { ShoppingHistoryCursor(it.completedAt, it.id) }
    checkShoppingResponse(cursors.map { it.id }.distinct().size == cursors.size &&
        cursors.zipWithNext().all { (a, b) -> earlier(b, a) } && (before == null || cursors.all { earlier(it, before) }))
    return ShoppingHistoryPage(trips, cursors.lastOrNull()?.takeIf { hasMore })
}
