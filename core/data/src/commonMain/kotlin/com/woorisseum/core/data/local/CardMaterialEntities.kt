package com.woorisseum.core.data.local

import androidx.room3.*

@Entity(tableName = "card_materials", foreignKeys = [ForeignKey(entity = CardEntity::class,
    parentColumns = ["id"], childColumns = ["cardId"], onDelete = ForeignKey.CASCADE)])
internal data class CardMaterialEntity(@PrimaryKey val cardId: String, val link: String, val revision: Long, val termsJson: String? = null)

@Entity(tableName = "card_material_photos", indices = [Index(value = ["cardId"])],
    foreignKeys = [ForeignKey(entity = CardMaterialEntity::class, parentColumns = ["cardId"],
        childColumns = ["cardId"], onDelete = ForeignKey.CASCADE)])
internal data class CardMaterialPhotoEntity(@PrimaryKey val id: String, val cardId: String,
    val name: String, val mimeType: String, val byteCount: Long, val position: Int)

@Dao
internal interface CardMaterialDao {
    @Query("SELECT * FROM card_materials WHERE cardId = :cardId")
    suspend fun find(cardId: String): CardMaterialEntity?
    @Query("SELECT * FROM card_material_photos WHERE cardId = :cardId ORDER BY position ASC, id ASC")
    suspend fun photos(cardId: String): List<CardMaterialPhotoEntity>
    @Query("SELECT id FROM card_material_photos")
    suspend fun referencedPhotoIds(): List<String>
    @Query("SELECT * FROM card_material_photos WHERE id = :id")
    suspend fun photo(id: String): CardMaterialPhotoEntity?
    @Insert suspend fun insert(row: CardMaterialEntity)
    @Query("UPDATE card_materials SET link = :link, termsJson = :termsJson, revision = revision + 1 WHERE cardId = :cardId AND revision = :expectedRevision")
    suspend fun update(cardId: String, link: String, termsJson: String?, expectedRevision: Long): Int
    @Query("DELETE FROM card_material_photos WHERE cardId = :cardId")
    suspend fun deletePhotos(cardId: String)
    @Insert suspend fun insertPhotos(rows: List<CardMaterialPhotoEntity>)
}
