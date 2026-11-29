package com.woorisseum.core.data.local

import androidx.room3.AutoMigration
import androidx.room3.ConstructedBy
import androidx.room3.Database
import androidx.room3.RoomDatabase
import androidx.room3.RoomDatabaseConstructor
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

/** 현재 장보기 목록을 추가하며 기존 카드·지출·예산·고정지출을 보존한다. */
@Database(
    entities = [CardEntity::class, ExpenseEntity::class, BudgetEntity::class, FixedExpenseEntity::class, FixedExpenseVersionEntity::class, ShoppingSettingsEntity::class, ShoppingCategoryEntity::class, ShoppingItemEntity::class, ShoppingTripEntity::class, ShoppingTripItemEntity::class],
    version = 5, exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4), AutoMigration(from = 4, to = 5)],
)
@ConstructedBy(WoorisseumDatabaseConstructor::class)
internal abstract class WoorisseumDatabase : RoomDatabase() {
    abstract fun shoppingTripDao(): ShoppingTripDao
    abstract fun shoppingDao(): ShoppingDao
    abstract fun fixedExpenseDao(): FixedExpenseDao
    abstract fun budgetDao(): BudgetDao
    abstract fun cardDao(): CardDao
    abstract fun expenseDao(): ExpenseDao
}

@Suppress("KotlinNoActualForExpect")
internal expect object WoorisseumDatabaseConstructor : RoomDatabaseConstructor<WoorisseumDatabase> {
    override fun initialize(): WoorisseumDatabase
}

internal const val DATABASE_NAME = "woorisseum.db"

internal fun buildDatabase(builder: RoomDatabase.Builder<WoorisseumDatabase>): WoorisseumDatabase =
    builder
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
        .build()
