package com.woorisseum.core.data.shopping

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable internal data class ShoppingEnvelope<T>(val ok: Boolean, val data: T? = null, val error: ShoppingRpcError? = null)
@Serializable internal data class ShoppingRpcError(val code: String, val field: String? = null, val details: JsonObject? = null)
@Serializable internal data class ShoppingSnapshotDto(
    @SerialName("household_id") val householdId: String,
    val revision: Long,
    @SerialName("categories_initialized") val initialized: Boolean,
    val categories: List<ShoppingCategoryDto>,
    val items: List<ShoppingItemDto>,
    @SerialName("completion_available") val completionAvailable: Boolean = false,
    @SerialName("trip_count") val tripCount: Long = 0,
    @SerialName("history_revision") val historyRevision: Long = 0,
)
@Serializable internal data class ShoppingCategoryDto(
    @SerialName("household_id") val householdId: String,
    val id: String, val name: String, val position: Long,
    @SerialName("content_revision") val contentRevision: Long, val revision: Long,
    @SerialName("deleted_at") val deletedAt: String?,
)
@Serializable internal data class ShoppingItemDto(
    @SerialName("household_id") val householdId: String,
    val id: String, val name: String, val quantity: String?, val memo: String?, val purchased: Boolean,
    @SerialName("category_id") val categoryId: String?,
    @SerialName("content_revision") val contentRevision: Long,
    @SerialName("purchase_revision") val purchaseRevision: Long,
    val revision: Long,
    @SerialName("deleted_at") val deletedAt: String?,
)
@Serializable internal data class ShoppingAckDto(
    @SerialName("household_id") val householdId: String,
    @SerialName("request_id") val requestId: String,
    val operation: String, val changed: Boolean,
    @SerialName("list_revision") val listRevision: Long,
)

@Serializable internal data class ShoppingHistoryDto(
    @SerialName("household_id") val householdId: String,
    @SerialName("has_more") val hasMore: Boolean,
    val trips: List<ShoppingTripDto>,
)
@Serializable internal data class ShoppingTripDto(val id: String,
    @SerialName("completed_at") val completedAt: String, val items: List<ShoppingTripItemDto>, val title: String? = null, val revision: Long = 0,
    val receipt: com.woorisseum.core.data.shopping.receipt.ShoppingReceiptDto? = null,
    @SerialName("receipt_revision") val receiptRevision: Long = 0)
@Serializable internal data class ShoppingTripItemDto(
    @SerialName("household_id") val householdId: String,
    @SerialName("trip_id") val tripId: String, val id: String, val position: Long,
    val name: String, val quantity: String?, val memo: String?,
    @SerialName("category_id") val categoryId: String?,
    @SerialName("category_name") val categoryName: String?,
)
