package com.woorisseum.core.data.shopping

import com.woorisseum.core.domain.shopping.*

internal class InvalidShoppingResponse : Exception("Invalid shopping response")
internal fun checkShoppingResponse(valid: Boolean) { if (!valid) throw InvalidShoppingResponse() }
internal fun String.isShoppingUuid(): Boolean = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}").matches(this)
internal data class RemoteShoppingList(val list: ShoppingList, val initialized: Boolean, val revision: Long)

/** 값 변환과 응답 무결성만 담당한다. 조회·상태 변경은 수행하지 않는다. */
internal fun ShoppingSnapshotDto.toDomain(scope: ShoppingScope.Shared): RemoteShoppingList {
    checkShoppingResponse(householdId == scope.householdId && householdId.isShoppingUuid() && revision >= 0)
    checkShoppingResponse(!initialized || revision > 0)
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
    return RemoteShoppingList(ShoppingList(categories, items, scope), initialized, revision)
}
