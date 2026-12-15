package com.woorisseum.core.data.shopping

import com.woorisseum.core.data.security.*
import com.woorisseum.core.data.shopping.receipt.*
import com.woorisseum.core.domain.shopping.receipt.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.SerializationException
import androidx.room3.withReadTransaction
import androidx.room3.withWriteTransaction
import androidx.sqlite.SQLiteException
import com.woorisseum.core.data.local.*
import com.woorisseum.core.domain.common.AppError
import com.woorisseum.core.domain.common.AppResult
import com.woorisseum.core.domain.shopping.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.uuid.Uuid
import kotlin.time.Clock
import kotlin.time.Instant

/** DB가 원본이다. 이름 중복 검사·참조 확인·쓰기를 같은 쓰기 트랜잭션에서 처리한다. */
internal class LocalShoppingRepository(private val database: WoorisseumDatabase, private val cipher: LocalFieldCipher) : ShoppingRepository {
    private val dao = database.shoppingDao()
    private val history = database.shoppingTripDao()

    override suspend fun initializeCategories(defaults: List<ShoppingCategoryDefinition>): AppResult<Unit> = storage {
        database.withWriteTransaction {
            if (dao.initialized() == 0) {
                if (defaults.map { it.category }.distinct().size != defaults.size ||
                    defaults.map { it.name.lowercase() }.distinct().size != defaults.size) return@withWriteTransaction invalid()
                defaults.forEachIndexed { index, definition ->
                    dao.insertCategory(ShoppingCategoryEntity(definition.category.id, definition.name,
                        definition.name.lowercase(), index.toLong()))
                }
                dao.initialize(ShoppingSettingsEntity())
            }
            success()
        }
    }

    override fun observeList(): Flow<AppResult<ShoppingList>> = dao.observeChanges()
        .map<List<String>, AppResult<ShoppingList>> {
            database.withReadTransaction {
                AppResult.Success(ShoppingList(dao.categories().map { it.toDomain() }, dao.items().map { it.toDomain() }, canFinish = true, tripCount = history.count(), historyRevision = history.titleChanges()))
            }
        }.distinctUntilChanged().catch { error ->
            if (error is SQLiteException) emit(AppResult.Failure(AppError.Storage)) else throw error
        }

    override suspend fun finishShopping(confirmedIds: Set<String>, scope: ShoppingScope): AppResult<Unit> = storage<Unit> {
        if (scope != ShoppingScope.Personal || confirmedIds.isEmpty()) return@storage invalid()
        database.withWriteTransaction {
            val names = dao.categories().associate { ShoppingCategory(it.id) to it.name }
            val completion = completeShopping(dao.items().map { it.toDomain() }, confirmedIds, Uuid.random().toString(), Clock.System.now(), names)
                ?: return@withWriteTransaction AppResult.Failure(AppError.Shopping(com.woorisseum.core.domain.common.ShoppingFailure.NothingToFinish))
            val trip = completion.trip
            history.insertTrip(ShoppingTripEntity(trip.id, trip.completedAt.toEpochMilliseconds()))
            history.insertItems(trip.items.mapIndexed { index, item -> ShoppingTripItemEntity(trip.id, item.id, index.toLong(),
                item.name, item.quantity, item.memo, item.category?.id, item.category?.let(names::get)) })
            trip.items.forEach { dao.deleteItem(it.id) }
            success()
        }
    }

    override suspend fun loadHistory(scope: ShoppingScope, before: ShoppingHistoryCursor?, limit: Int): AppResult<ShoppingHistoryPage> = storage<ShoppingHistoryPage> {
        if (scope != ShoppingScope.Personal || limit !in 1..50) return@storage invalid()
        database.withReadTransaction {
            val rows = history.page(before?.completedAt?.toEpochMilliseconds(), before?.id, limit + 1)
            val trips = rows.take(limit).map { readTrip(it) }
            AppResult.Success(ShoppingHistoryPage(trips, trips.lastOrNull()?.takeIf { rows.size > limit }?.let { ShoppingHistoryCursor(it.completedAt, it.id) }))
        }
    }

    private suspend fun readTrip(row: ShoppingTripEntity): ShoppingTrip {
        val entries = history.items(row.id)
        val metadata = history.title(row.id)
        val receiptRow = history.receipt(row.id)
        val receipt = receiptRow?.let { receiptJson.decodeFromString<ShoppingReceiptDto>(
            requireNotNull(cipher.open(it.payloadCipher, "shopping-receipt:${row.id}"))).toDomain() }
        return ShoppingTrip(
            row.id, Instant.fromEpochMilliseconds(row.completedAt),
            entries.map { item -> ShoppingItem(item.itemId, item.name, item.quantity, item.memo, true,
                item.categoryId?.let(::ShoppingCategory)) },
            entries.mapNotNull { item -> item.categoryId?.let { ShoppingCategory(it) to requireNotNull(item.categoryName) } }.toMap(),
            cipher.open(metadata?.titleCipher, "shopping-trip:${row.id}:title"), metadata?.revision ?: 0, receipt, receiptRow?.revision ?: 0,
        )
    }

    override suspend fun loadTrip(scope: ShoppingScope, tripId: String): AppResult<ShoppingTrip> = storage<ShoppingTrip> {
        if (scope != ShoppingScope.Personal) return@storage invalid()
        database.withReadTransaction { history.trip(tripId)?.let { AppResult.Success(readTrip(it)) } ?: missing() }
    }

    override suspend fun renameTrip(scope: ShoppingScope, tripId: String, title: String?, expectedRevision: Long): AppResult<Unit> = storage<Unit> {
        if (scope != ShoppingScope.Personal || !ShoppingText.valid(title) || !validRevision(expectedRevision)) return@storage invalid()
        database.withWriteTransaction {
            if (history.trip(tripId) == null) return@withWriteTransaction missing()
            val old = history.title(tripId)
            if ((old?.revision ?: 0) != expectedRevision) return@withWriteTransaction conflict()
            val value = ShoppingText.optional(title)
            if (cipher.open(old?.titleCipher, "shopping-trip:$tripId:title") == value) return@withWriteTransaction success()
            if (history.titleChanges() == Long.MAX_VALUE) return@withWriteTransaction invalid()
            val encoded = cipher.seal(value, "shopping-trip:$tripId:title")
            if (old == null) history.insertTitle(ShoppingTripTitleEntity(tripId, encoded, 1))
            else if (history.rename(tripId, encoded, expectedRevision) != 1) return@withWriteTransaction conflict()
            success()
        }
    }

    override suspend fun deleteTrip(scope: ShoppingScope, tripId: String, titleRevision: Long, receiptRevision: Long, requestId: String): AppResult<Unit> = storage<Unit> {
        if (scope != ShoppingScope.Personal || tripId.isBlank() || titleRevision < 0 || receiptRevision < 0) return@storage invalid()
        database.withWriteTransaction {
            if (history.deleted(tripId) > 0) return@withWriteTransaction success()
            if (history.trip(tripId) == null) return@withWriteTransaction missing()
            if ((history.title(tripId)?.revision ?: 0) != titleRevision || (history.receipt(tripId)?.revision ?: 0) != receiptRevision)
                return@withWriteTransaction conflict()
            history.markDeleted(ShoppingTripDeletionEntity(tripId, Clock.System.now().toEpochMilliseconds()))
            history.deleteReceipt(tripId)
            history.deleteTitle(tripId)
            history.deleteItems(tripId)
            check(history.deleteTrip(tripId) == 1)
            success()
        }
    }

    override suspend fun saveReceipt(scope: ShoppingScope, input: SaveShoppingReceipt): AppResult<Unit> = storage<Unit> {
        if (scope != ShoppingScope.Personal || input.tripId.isBlank() || input.createTrip && input.expectedRevision != 0L || !input.receipt.isValid() || !validRevision(input.expectedRevision)) return@storage invalid()
        database.withWriteTransaction {
            if (history.deleted(input.tripId) > 0) return@withWriteTransaction missing()
            val old = history.receipt(input.tripId)
            val exists = history.trip(input.tripId) != null
            if (input.createTrip && exists || !input.createTrip && !exists) return@withWriteTransaction conflict()
            if ((old?.revision ?: 0) != input.expectedRevision || history.titleChanges() == Long.MAX_VALUE) return@withWriteTransaction conflict()
            if (input.createTrip) {
                history.insertTrip(ShoppingTripEntity(input.tripId, Clock.System.now().toEpochMilliseconds()))
                history.insertItems(input.receipt.items.mapIndexed { index, item -> ShoppingTripItemEntity(input.tripId, item.id, index.toLong(),
                    item.name, item.quantity, item.memo, item.categoryId, item.categoryName) })
            }
            val payload = requireNotNull(cipher.seal(receiptJson.encodeToString(input.receipt.toDto()), "shopping-receipt:${input.tripId}"))
            if (old == null) history.insertReceipt(ShoppingTripReceiptEntity(input.tripId, payload, 1))
            else if (history.updateReceipt(input.tripId, payload, input.expectedRevision) != 1) return@withWriteTransaction conflict()
            success()
        }
    }

    override suspend fun addItem(input: ShoppingItemInput, scope: ShoppingScope): AppResult<Unit> = storage {
        database.withWriteTransaction {
            if (scope != ShoppingScope.Personal || !validInput(input)) return@withWriteTransaction invalid()
            if (dao.duplicateItem(input.name.trim(), "") > 0) return@withWriteTransaction conflict()
            dao.insertItem(input.toEntity(Uuid.random().toString()))
            success()
        }
    }

    override suspend fun updateItem(id: String, input: ShoppingItemInput, expectedRevision: Long, scope: ShoppingScope): AppResult<Unit> = storage {
        database.withWriteTransaction {
            val current = dao.item(id) ?: return@withWriteTransaction missing()
            if (scope != ShoppingScope.Personal || !validRevision(expectedRevision) || !validInput(input)) return@withWriteTransaction invalid()
            if (current.revision != expectedRevision || dao.duplicateItem(input.name.trim(), id) > 0) return@withWriteTransaction conflict()
            val value = input.toEntity(id)
            if (dao.updateItem(id, value.name, value.quantity, value.memo, value.categoryId, expectedRevision) != 1) {
                return@withWriteTransaction conflict()
            }
            success()
        }
    }

    override suspend fun setPurchased(id: String, purchased: Boolean, expectedRevision: Long, scope: ShoppingScope): AppResult<Unit> = storage {
        if (scope != ShoppingScope.Personal || expectedRevision != 0L) return@storage invalid()
        if (dao.setPurchased(id, purchased) == 1) success() else missing()
    }
    override suspend fun deleteItem(id: String, expectedRevision: Long, scope: ShoppingScope): AppResult<Unit> = storage {
        database.withWriteTransaction {
            if (scope != ShoppingScope.Personal) return@withWriteTransaction invalid()
            val row = dao.item(id) ?: return@withWriteTransaction success()
            if (row.revision != expectedRevision) return@withWriteTransaction conflict()
            dao.deleteItem(id); success()
        }
    }

    override suspend fun addCategory(name: String, scope: ShoppingScope): AppResult<Unit> = storage {
        database.withWriteTransaction {
            val value = ShoppingText.normalize(name)
            if (scope != ShoppingScope.Personal || !ShoppingText.valid(value, true)) return@withWriteTransaction invalid()
            if (value.isEmpty()) return@withWriteTransaction invalid()
            if (dao.duplicateCategory(value.lowercase(), "") > 0) return@withWriteTransaction conflict()
            val categories = dao.categories()
            categories.forEachIndexed { index, row -> dao.position(row.id, index.toLong()) }
            dao.insertCategory(ShoppingCategoryEntity(Uuid.random().toString(), value, value.lowercase(), categories.size.toLong()))
            success()
        }
    }

    override suspend fun renameCategory(category: ShoppingCategory, name: String, expectedRevision: Long, scope: ShoppingScope): AppResult<Unit> = storage {
        database.withWriteTransaction {
            val current = dao.category(category.id) ?: return@withWriteTransaction missing()
            val value = ShoppingText.normalize(name)
            if (scope != ShoppingScope.Personal || !ShoppingText.valid(value, true)) return@withWriteTransaction invalid()
            if (value.isEmpty() || !validRevision(expectedRevision)) return@withWriteTransaction invalid()
            if (current.revision != expectedRevision || dao.duplicateCategory(value.lowercase(), category.id) > 0) return@withWriteTransaction conflict()
            if (dao.renameCategory(category.id, value, value.lowercase(), expectedRevision) == 1) success() else conflict()
        }
    }

    override suspend fun deleteCategory(category: ShoppingCategory, expectedRevision: Long, expectedItemCount: Int?, scope: ShoppingScope): AppResult<Unit> = storage {
        database.withWriteTransaction {
            if (scope != ShoppingScope.Personal) return@withWriteTransaction invalid()
            val current = dao.category(category.id) ?: return@withWriteTransaction success()
            if (expectedItemCount != null && dao.items().count { it.categoryId == category.id } != expectedItemCount)
                return@withWriteTransaction AppResult.Failure(com.woorisseum.core.domain.common.AppError.Shopping(com.woorisseum.core.domain.common.ShoppingFailure.CategoryUsageChanged))
            if (current.revision != expectedRevision) return@withWriteTransaction conflict()
            if (dao.items().any { it.categoryId == category.id && !validRevision(it.revision) }) return@withWriteTransaction invalid()
            dao.clearCategory(category.id)
            dao.deleteCategory(category.id)
            dao.categories().forEachIndexed { index, row -> dao.position(row.id, index.toLong()) }
            success()
        }
    }

    override suspend fun moveCategory(category: ShoppingCategory, before: ShoppingCategory?, scope: ShoppingScope): AppResult<Unit> = storage {
        database.withWriteTransaction {
            if (scope != ShoppingScope.Personal) return@withWriteTransaction invalid()
            val current = dao.categories()
            val moving = current.find { it.id == category.id } ?: return@withWriteTransaction missing()
            if (category == before) return@withWriteTransaction success()
            val reordered = current.filterNot { it.id == moving.id }.toMutableList()
            val target = if (before == null) reordered.size else reordered.indexOfFirst { it.id == before.id }
            if (target < 0) return@withWriteTransaction missing()
            reordered.add(target, moving)
            reordered.forEachIndexed { index, row -> if (row.position != index.toLong()) dao.position(row.id, index.toLong()) }
            success()
        }
    }

    private suspend fun validInput(input: ShoppingItemInput): Boolean = ShoppingText.valid(input.name, true) && ShoppingText.valid(input.quantity) && ShoppingText.valid(input.memo) &&
        (input.category?.let { dao.category(it.id) != null } != false)
}
private fun validRevision(value: Long) = value >= 0 && value < Long.MAX_VALUE
private fun success() = AppResult.Success(Unit)
private fun invalid() = AppResult.Failure(AppError.InvalidInput)
private fun conflict() = AppResult.Failure(AppError.Conflict)
private fun missing() = AppResult.Failure(AppError.NotFound)
private suspend fun <T> storage(block: suspend () -> AppResult<T>): AppResult<T> = try { block() }
catch (_: SerializationException) { AppResult.Failure(AppError.Storage) }
catch (_: InvalidShoppingResponse) { AppResult.Failure(AppError.Storage) }
catch (_: LocalCryptoException) { AppResult.Failure(AppError.Storage) }
catch (_: SQLiteException) { AppResult.Failure(AppError.Storage) }
