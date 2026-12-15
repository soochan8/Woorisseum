package com.woorisseum.core.data.local

import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey

@Entity(tableName = "shopping_trips", indices = [Index(value = ["completedAt", "id"])])
internal data class ShoppingTripEntity(@PrimaryKey val id: String, val completedAt: Long)

/** 현재 물품·카테고리와 FK를 연결하지 않아 나중의 변경·삭제와 독립적으로 보존한다. */
@Entity(tableName = "shopping_trip_items", primaryKeys = ["tripId", "itemId"],
    indices = [Index(value = ["itemId"], unique = true), Index(value = ["tripId", "position", "itemId"])],
    foreignKeys = [ForeignKey(entity = ShoppingTripEntity::class, parentColumns = ["id"], childColumns = ["tripId"], onDelete = ForeignKey.RESTRICT)])
internal data class ShoppingTripItemEntity(val tripId: String, val itemId: String, val position: Long,
    val name: String, val quantity: String?, val memo: String?, val categoryId: String?, val categoryName: String?)

/** 구매 당시 내역과 분리한 편집 정보. 제목은 OS 키로 암호화한다. */
@Entity(tableName = "shopping_trip_titles", foreignKeys = [ForeignKey(entity = ShoppingTripEntity::class,
    parentColumns = ["id"], childColumns = ["tripId"], onDelete = ForeignKey.RESTRICT)])
internal data class ShoppingTripTitleEntity(@PrimaryKey val tripId: String, val titleCipher: String?, val revision: Long)

/** 영수증 보완본은 구매 당시 스냅샷과 분리하고 전체 payload를 암호화한다. */
@Entity(tableName = "shopping_trip_receipts", foreignKeys = [ForeignKey(entity = ShoppingTripEntity::class,
    parentColumns = ["id"], childColumns = ["tripId"], onDelete = ForeignKey.RESTRICT)])
internal data class ShoppingTripReceiptEntity(@PrimaryKey val tripId: String, val payloadCipher: String, val revision: Long)

/** 삭제한 ID만 남겨 오래된 등록 요청이 기록을 되살리는 것을 방지한다. */
@Entity(tableName = "shopping_trip_deletions")
internal data class ShoppingTripDeletionEntity(@PrimaryKey val tripId: String, val deletedAt: Long)
