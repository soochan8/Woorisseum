package com.woorisseum.core.data.shopping

import com.woorisseum.core.data.remote.toRemoteError
import com.woorisseum.core.domain.auth.SessionRepository
import com.woorisseum.core.domain.common.*
import com.woorisseum.core.domain.shopping.ShoppingScope
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.exceptions.HttpRequestException
import io.github.jan.supabase.exceptions.RestException
import io.github.jan.supabase.postgrest.postgrest
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.io.IOException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*

internal enum class ShoppingOperation(val rpc: String) {
    INITIALIZE("initialize_shared_shopping_v1"), ADD_ITEM("add_shared_shopping_item_v1"),
    UPDATE_ITEM("update_shared_shopping_item_v1"), SET_PURCHASED("set_shared_shopping_purchased_v1"),
    DELETE_ITEM("delete_shared_shopping_item_v1"), ADD_CATEGORY("add_shared_shopping_category_v1"),
    RENAME_CATEGORY("rename_shared_shopping_category_v1"), DELETE_CATEGORY("delete_shared_shopping_category_v1"),
    MOVE_CATEGORY("move_shared_shopping_category_v1"),
}
/** 전송 재시도에서도 동일한 작업 ID·입력을 사용한다. 입력은 로그 문자열에 넣지 않는다. */
internal class ShoppingCommand(val scope: ShoppingScope.Shared, val requestId: String,
    val operation: ShoppingOperation, val arguments: JsonObject)

internal class SupabaseShoppingDataSource(private val client: SupabaseClient, private val sessions: SessionRepository) {
    private val realtime = ShoppingRealtimeDataSource(client, sessions)
    fun changes(scope: ShoppingScope.Shared) = realtime.observe(scope)

    suspend fun load(scope: ShoppingScope.Shared): AppResult<RemoteShoppingList> = request {
        client.postgrest.rpc("get_shared_shopping_list_v1", buildJsonObject { put("p_household_id", scope.householdId) })
            .decodeAs<ShoppingEnvelope<ShoppingSnapshotDto>>().result { it.toDomain(scope) }
    }
    suspend fun execute(command: ShoppingCommand): AppResult<Unit> = request {
        val input = JsonObject(command.arguments + mapOf("p_household_id" to JsonPrimitive(command.scope.householdId),
            "p_request_id" to JsonPrimitive(command.requestId)))
        client.postgrest.rpc(command.operation.rpc, input).decodeAs<ShoppingEnvelope<ShoppingAckDto>>().result {
            checkShoppingResponse(it.householdId == command.scope.householdId && it.requestId == command.requestId &&
                it.operation == command.operation.name && it.listRevision > 0)
            Unit // 성공 영수증의 오래된 item을 현재 목록에 덮어쓰지 않는다.
        }
    }
    private suspend fun <T> request(block: suspend () -> AppResult<T>): AppResult<T> = try {
        when (val session = sessions.ensureSession()) {
            is AppResult.Failure -> session
            is AppResult.Success -> block()
        }
    } catch (cancelled: CancellationException) { throw cancelled
    } catch (error: RestException) { AppResult.Failure(error.toRemoteError())
    } catch (_: HttpRequestException) { AppResult.Failure(AppError.Remote(RemoteFailure.Network))
    } catch (_: HttpRequestTimeoutException) { AppResult.Failure(AppError.Remote(RemoteFailure.Network))
    } catch (_: IOException) { AppResult.Failure(AppError.Remote(RemoteFailure.Network))
    } catch (_: SerializationException) { AppResult.Failure(AppError.Remote(RemoteFailure.InvalidResponse))
    } catch (_: InvalidShoppingResponse) { AppResult.Failure(AppError.Remote(RemoteFailure.InvalidResponse)) }
}

private fun <T,R> ShoppingEnvelope<T>.result(mapper: (T) -> R): AppResult<R> {
    checkShoppingResponse(if (ok) data != null && error == null else data == null && error != null)
    if (ok) return AppResult.Success(mapper(data ?: throw InvalidShoppingResponse()))
    val failure = when (error?.code) {
        "HOUSEHOLD_UNAVAILABLE" -> AppError.Shopping(ShoppingFailure.ScopeChanged)
        "LIST_NOT_INITIALIZED" -> AppError.Shopping(ShoppingFailure.InitializationRequired)
        "INITIALIZATION_CONFLICT" -> AppError.Shopping(ShoppingFailure.InitializationConflict)
        "CATEGORY_USAGE_CHANGED" -> AppError.Shopping(ShoppingFailure.CategoryUsageChanged)
        "DUPLICATE_NAME" -> AppError.Shopping(ShoppingFailure.DuplicateName)
        "INVALID_ARGUMENT", "RESERVED_NAME" -> AppError.InvalidInput
        "ITEM_NOT_FOUND", "CATEGORY_NOT_FOUND" -> AppError.NotFound
        "VERSION_CONFLICT", "ID_ALREADY_EXISTS" -> AppError.Conflict
        else -> AppError.Remote(RemoteFailure.InvalidResponse)
    }
    return AppResult.Failure(failure)
}
