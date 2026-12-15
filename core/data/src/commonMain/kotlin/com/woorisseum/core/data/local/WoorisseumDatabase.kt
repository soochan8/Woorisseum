package com.woorisseum.core.data.local

import androidx.room3.AutoMigration
import androidx.room3.ConstructedBy
import androidx.room3.Database
import androidx.room3.RoomDatabase
import androidx.room3.RoomDatabaseConstructor
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

/** 기존 구매 기록을 보존하고 장보기 제목·영수증 보완본을 별도 암호화 테이블에 저장한다. */
@Database(
    entities = [CardSharingEntity::class, FinanceWorkspaceEntity::class, FinancePendingEntity::class, CardMaterialEntity::class, CardMaterialPhotoEntity::class, CardEntity::class, ExpenseEntity::class, BudgetEntity::class, FixedExpenseEntity::class, FixedExpenseVersionEntity::class, ShoppingSettingsEntity::class, ShoppingCategoryEntity::class, ShoppingItemEntity::class, ShoppingTripEntity::class, ShoppingTripTitleEntity::class, ShoppingTripReceiptEntity::class, ShoppingTripDeletionEntity::class, ShoppingTripItemEntity::class],
    version = 17, exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4), AutoMigration(from = 4, to = 5), AutoMigration(from = 5, to = 6), AutoMigration(from = 6, to = 7), AutoMigration(from = 7, to = 8), AutoMigration(from = 8, to = 9), AutoMigration(from = 9, to = 10), AutoMigration(from = 10, to = 11), AutoMigration(from = 11, to = 12), AutoMigration(from = 12, to = 13), AutoMigration(from = 13, to = 14), AutoMigration(from = 14, to = 15), AutoMigration(from = 15, to = 16), AutoMigration(from = 16, to = 17)],
)
@ConstructedBy(WoorisseumDatabaseConstructor::class)
internal abstract class WoorisseumDatabase : RoomDatabase() {
    abstract fun cardSharingDao(): CardSharingDao
    abstract fun financeDao(): FinanceDao
    abstract fun shoppingTripDao(): ShoppingTripDao
    abstract fun shoppingDao(): ShoppingDao
    abstract fun fixedExpenseDao(): FixedExpenseDao
    abstract fun budgetDao(): BudgetDao
    abstract fun cardMaterialDao(): CardMaterialDao
    abstract fun cardDao(): CardDao
    abstract fun expenseDao(): ExpenseDao
}

@Suppress("KotlinNoActualForExpect")
internal expect object WoorisseumDatabaseConstructor : RoomDatabaseConstructor<WoorisseumDatabase> {
    override fun initialize(): WoorisseumDatabase
}

internal const val DATABASE_NAME = "woorisseum.db"

internal fun buildDatabase(builder: RoomDatabase.Builder<WoorisseumDatabase>, cipher: com.woorisseum.core.data.security.LocalFieldCipher, files: com.woorisseum.core.data.transaction.card.material.CardMaterialFileStore): WoorisseumDatabase =
    builder
        .addCallback(com.woorisseum.core.data.security.LocalPrivacyMigration(cipher, files))
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
        .build()
