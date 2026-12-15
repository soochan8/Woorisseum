package com.woorisseum.core.data.di

import com.woorisseum.core.data.local.WoorisseumDatabase
import com.woorisseum.core.data.budget.LocalBudgetRepository
import com.woorisseum.core.domain.budget.repository.BudgetRepository
import com.woorisseum.core.data.transaction.LocalExpenseRepository
import com.woorisseum.core.domain.transaction.repository.ExpenseRepository
import com.woorisseum.core.data.transaction.card.InMemoryCardRepository
import com.woorisseum.core.data.transaction.card.LocalCardRepository
import com.woorisseum.core.domain.transaction.card.CardRepository
import com.woorisseum.core.domain.shopping.ShoppingRepository
import com.woorisseum.core.data.shopping.LocalShoppingRepository
import com.woorisseum.core.data.shopping.DefaultShoppingRepository
import com.woorisseum.core.data.shopping.SupabaseShoppingDataSource
import com.woorisseum.core.data.auth.SupabaseConfig
import org.koin.dsl.module
import com.woorisseum.core.data.transaction.fixed.LocalFixedExpenseRepository
import com.woorisseum.core.domain.transaction.fixed.FixedExpenseRepository

val dataModule = module {
    single<com.woorisseum.core.domain.transaction.capture.ExpenseCaptureRepository> {
        com.woorisseum.core.data.transaction.capture.LocalExpenseCaptureRepository()
    }
    single { com.woorisseum.core.data.transaction.finance.SupabaseFinanceDataSource(get(), get()) }
    single { com.woorisseum.core.data.transaction.finance.FinanceStore(get(), get(), get(),
        if (get<SupabaseConfig>().isConfigured) get<com.woorisseum.core.data.transaction.finance.SupabaseFinanceDataSource>() else null, get()) }
    single<com.woorisseum.core.domain.transaction.finance.FinanceWorkspaceRepository> {
        get<com.woorisseum.core.data.transaction.finance.FinanceStore>()
    }
    single { com.woorisseum.core.data.transaction.card.material.LocalCardMaterialRepository(get(), get(), get()) }
    single<com.woorisseum.core.domain.transaction.card.material.CardMaterialRepository> {
        get<com.woorisseum.core.data.transaction.card.material.LocalCardMaterialRepository>()
    }
    single<com.woorisseum.core.domain.shopping.ShoppingPresenceRepository> {
        com.woorisseum.core.data.shopping.SupabaseShoppingPresenceRepository(
            if (get<SupabaseConfig>().isConfigured) get<io.github.jan.supabase.SupabaseClient>() else null, get(), get())
    }
    single { SupabaseShoppingDataSource(get(), get()) }
    single<com.woorisseum.core.domain.shopping.receipt.ShoppingReceiptRecognizer> {
        com.woorisseum.core.data.shopping.receipt.LocalShoppingReceiptRecognizer()
    }
    single<ShoppingRepository> { DefaultShoppingRepository(LocalShoppingRepository(get(), get()), get(),
        if (get<SupabaseConfig>().isConfigured) get<SupabaseShoppingDataSource>() else null) }
    single<FixedExpenseRepository> { LocalFixedExpenseRepository(get()) }
    single<BudgetRepository> { LocalBudgetRepository(get<WoorisseumDatabase>().budgetDao()) }
    single<ExpenseRepository> { com.woorisseum.core.data.transaction.finance.DefaultExpenseRepository(get(), LocalExpenseRepository(get(), get()), get(), get()) }
    single<CardRepository> { com.woorisseum.core.data.transaction.finance.DefaultCardRepository(get(), LocalCardRepository(get<WoorisseumDatabase>().cardDao(), get(), get()), get(), get()) }
}

/** IDE Preview에서만 쓰는 별도 메모리 저장소다. 운영 바인딩을 대체하지 않는다. */
val previewDataModule = module {
    single<CardRepository> { InMemoryCardRepository() }
}
