package com.woorisseum.core.data.transaction.finance

import com.woorisseum.core.data.remote.toRemoteError
import com.woorisseum.core.domain.auth.SessionRepository
import com.woorisseum.core.domain.common.*
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.exceptions.*
import io.github.jan.supabase.postgrest.postgrest
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.io.IOException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*

internal data class FinanceSnapshot(val cards: List<JsonObject>, val expenses: List<JsonObject>)
internal class InvalidFinanceResponse : IllegalStateException()
internal fun financeCheck(valid: Boolean) { if (!valid) throw InvalidFinanceResponse() }
internal fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw InvalidFinanceResponse()
internal fun JsonObject.optionalText(key: String): String? = get(key)?.takeUnless { it == JsonNull }?.let {
    (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: throw InvalidFinanceResponse()
}
internal fun JsonObject.number(key: String): Long = text(key).toLongOrNull() ?: throw InvalidFinanceResponse()
internal fun JsonObject.deleted(): Boolean = (get("deleted") as? JsonPrimitive)?.booleanOrNull ?: throw InvalidFinanceResponse()

/** SDK와 JSON은 data 안에만 둔다. 모든 페이지가 같은 버전일 때만 스냅샷을 전달한다. */
internal class SupabaseFinanceDataSource(private val client: SupabaseClient, private val sessions: SessionRepository) {
    private val realtime = FinanceRealtimeDataSource(client, sessions)
    fun changes(scope: com.woorisseum.core.domain.transaction.finance.FinanceScope.Shared) = realtime.observe(scope)

    suspend fun snapshot(householdId: String): AppResult<FinanceSnapshot> = request {
        repeat(3) {
            val cards = mutableListOf<JsonObject>(); val expenses = mutableListOf<JsonObject>()
            var revision: Long? = null
            var stale = false
            for ((entity, rows) in listOf("CARD" to cards, "EXPENSE" to expenses)) {
                var cursor: String? = null
                val ids = mutableSetOf<String>()
                do {
                    val page = client.postgrest.rpc("get_shared_finance_page_v1", buildJsonObject {
                        put("p_household_id", householdId); put("p_entity", entity)
                        put("p_after_id", cursor?.let(::JsonPrimitive) ?: JsonNull)
                        put("p_expected_revision", revision?.toString()?.let(::JsonPrimitive) ?: JsonNull)
                    }).decodeAs<JsonObject>()
                    if (page["ok"]?.jsonPrimitive?.booleanOrNull != true) {
                        if (page.optionalText("error") == "STALE_SNAPSHOT") { stale = true; break }
                        return@request AppResult.Failure(page.failure())
                    }
                    financeCheck(page.text("household_id") == householdId)
                    val version = page.number("revision")
                    financeCheck(version > 0 && (revision == null || revision == version))
                    revision = version
                    val pageRows = page["rows"] as? JsonArray ?: throw InvalidFinanceResponse()
                    financeCheck(pageRows.size <= 100)
                    pageRows.forEach { raw ->
                        val row = raw as? JsonObject ?: throw InvalidFinanceResponse()
                        val id = row.text("id")
                        financeCheck(ids.add(id))
                        rows.add(row)
                    }
                    val next = page.optionalText("next_id")
                    financeCheck(next == null || (pageRows.size == 100 && next == rows.last().text("id") && next != cursor))
                    cursor = next
                } while (cursor != null)
                if (stale) break
            }
            if (!stale) return@request AppResult.Success(FinanceSnapshot(cards, expenses))
        }
        AppResult.Failure(AppError.Conflict)
    }

    suspend fun execute(command: com.woorisseum.core.data.local.FinancePendingEntity): AppResult<JsonObject> = request {
        val payload = Json.parseToJsonElement(command.payload) as JsonObject
        val latest=command.operation=="BATCH_UPDATE_EXPENSES" || (payload["tags"] as? JsonArray)?.any { it.jsonPrimitive.contentOrNull=="EXCLUDED" }==true
        val tagged=command.operation=="SET_EXPENSE_TAGS" || command.operation in setOf("ADD_EXPENSE","UPDATE_EXPENSE") && "tags" in payload
        val overrideSpender=command.operation=="UPDATE_EXPENSE" && payload["allow_card_spender_override"]?.jsonPrimitive?.booleanOrNull==true
        val rpc=when {
            latest->"mutate_shared_finance_v5"
            overrideSpender->"mutate_shared_finance_v4"
            tagged->"mutate_shared_finance_v2"
            command.operation in setOf("ADD_CARD","UPDATE_CARD")->"mutate_shared_finance_v3"
            else->"mutate_shared_finance_v1"
        }
        val response = try { client.postgrest.rpc(rpc, buildJsonObject {
            put("p_household_id", command.householdId); put("p_request_id", command.requestId)
            put("p_operation", command.operation); put("p_input", Json.parseToJsonElement(command.payload))
        }).decodeAs<JsonObject>() } catch (error: RestException) {
            if (error.statusCode == 404) return@request AppResult.Failure(AppError.Finance(FinanceFailure.ServerUpdateRequired))
            throw error
        }
        if (response["ok"]?.jsonPrimitive?.booleanOrNull != true) return@request AppResult.Failure(response.failure())
        financeCheck(response.text("household_id") == command.householdId && response.text("request_id") == command.requestId &&
            response.text("operation") == command.operation && response.number("revision") > 0)
        AppResult.Success(response["data"] as? JsonObject ?: throw InvalidFinanceResponse())
    }

    private suspend fun <T> request(block: suspend () -> AppResult<T>): AppResult<T> = try {
        when (val session = sessions.ensureSession()) {
            is AppResult.Failure -> if (session.error == AppError.NotFound) AppResult.Failure(AppError.Remote(RemoteFailure.Authentication)) else session
            is AppResult.Success -> block()
        }
    } catch (e: CancellationException) { throw e
    } catch (e: RestException) { AppResult.Failure(e.toRemoteError())
    } catch (_: HttpRequestException) { AppResult.Failure(AppError.Remote(RemoteFailure.Network))
    } catch (_: HttpRequestTimeoutException) { AppResult.Failure(AppError.Remote(RemoteFailure.Network))
    } catch (_: IOException) { AppResult.Failure(AppError.Remote(RemoteFailure.Network))
    } catch (_: SerializationException) { AppResult.Failure(AppError.Remote(RemoteFailure.InvalidResponse))
    } catch (_: InvalidFinanceResponse) { AppResult.Failure(AppError.Remote(RemoteFailure.InvalidResponse)) }
}

private fun JsonObject.failure(): AppError = when (optionalText("error")) {
    "HOUSEHOLD_UNAVAILABLE" -> AppError.Finance(FinanceFailure.ScopeChanged)
    "CONFLICT", "REQUEST_ID_REUSED", "STALE_SNAPSHOT" -> AppError.Conflict
    "NOT_FOUND" -> AppError.NotFound
    "INVALID_ARGUMENT", "CARD_UNAVAILABLE", "IMPORT_TOO_LARGE" -> AppError.InvalidInput
    else -> AppError.Remote(RemoteFailure.InvalidResponse)
}
