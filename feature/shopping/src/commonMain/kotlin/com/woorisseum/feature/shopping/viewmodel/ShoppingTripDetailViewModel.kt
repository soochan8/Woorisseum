package com.woorisseum.feature.shopping.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.woorisseum.core.domain.common.AppResult
import com.woorisseum.core.domain.shopping.*
import com.woorisseum.feature.shopping.model.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 상세는 ID로 조회한다. 제목 초안은 실시간 갱신과 분리하고 저장 시 버전을 비교한다. */
class ShoppingTripDetailViewModel(private val tripId: String, private val repository: ShoppingRepository) : ViewModel() {
    private val mutableState = MutableStateFlow(ShoppingTripDetailUiState())
    val uiState = mutableState.asStateFlow()
    private var scope: ShoppingScope? = null
    private var historyRevision: Long? = null
    private var readJob: Job? = null
    private var saveJob: Job? = null
    private var generation = 0

    // 목록의 단일 실시간 구독을 공유하며 상세에서 별도 구독을 만들지 않는다.
    fun updateContext(value: ShoppingScope, ready: Boolean, revision: Long, sourceError: ShoppingStorageError?) {
        val scopeChanged = scope != value
        val revisionChanged = historyRevision != revision
        val becameReady = ready && !mutableState.value.ready
        if (scopeChanged) {
            generation++
            readJob?.cancel()
            saveJob?.cancel()
            mutableState.value = ShoppingTripDetailUiState()
            scope = value
            historyRevision = null
        }
        mutableState.update { it.copy(ready = ready, error = sourceError ?: it.error) }
        if (ready && (scopeChanged || revisionChanged || becameReady)) {
            historyRevision = revision
            load()
        }
    }

    fun onIntent(intent: ShoppingTripDetailUiIntent) {
        when (intent) {
            ShoppingTripDetailUiIntent.Retry -> load()
            ShoppingTripDetailUiIntent.OpenTitle -> {
                val state = mutableState.value
                val trip = state.trip ?: return
                if (!state.ready || state.loading || state.error != null) return
                mutableState.update { it.copy(editor = it.editor?.copy(visible = true) ?: ShoppingTripTitleDraft(trip.title.orEmpty(), trip.revision)) }
            }
            ShoppingTripDetailUiIntent.CloseTitle -> mutableState.update {
                if (it.editor?.saving == true) it else it.copy(editor = it.editor?.takeIf { draft -> draft.error == ShoppingStorageError.PENDING_WRITE }?.copy(visible = false))
            }
            is ShoppingTripDetailUiIntent.ChangeTitle -> mutableState.update { state ->
                val editor = state.editor ?: return@update state
                if (editor.saving || editor.error == ShoppingStorageError.PENDING_WRITE) state
                else state.copy(editor = editor.copy(text = intent.value, error = null))
            }
            ShoppingTripDetailUiIntent.ReloadTitle -> {
                if (mutableState.value.editor?.saving == true || mutableState.value.editor?.error == ShoppingStorageError.PENDING_WRITE) return
                mutableState.update { it.copy(editor = null) }
                load(reopenTitle = true)
            }
            ShoppingTripDetailUiIntent.SaveTitle -> save()
        }
    }

    private fun load(reopenTitle: Boolean = false) {
        val currentScope = scope ?: return
        if (!mutableState.value.ready) return
        readJob?.cancel()
        val version = ++generation
        mutableState.update { it.copy(loading = true, error = null) }
        readJob = viewModelScope.launch {
            val result = repository.loadTrip(currentScope, tripId)
            if (version != generation || currentScope != scope) return@launch
            mutableState.update { state ->
                when (result) {
                    is AppResult.Failure -> state.copy(loading = false, error = result.error.toUi(),
                        trip = state.trip.takeUnless { result.error == com.woorisseum.core.domain.common.AppError.NotFound },
                        editor = state.editor.takeUnless { result.error == com.woorisseum.core.domain.common.AppError.NotFound })
                    is AppResult.Success -> {
                        val trip = result.data
                        val editor = state.editor
                        // 응답 유실 후 목록의 재시도로 저장이 확인된 경우 초안을 해제한다.
                        val confirmed = editor?.error == ShoppingStorageError.PENDING_WRITE && trip.revision > editor.revision &&
                            trip.title == ShoppingText.optional(editor.text)
                        state.copy(trip = trip, loading = false, error = null, editor = when {
                            reopenTitle -> ShoppingTripTitleDraft(trip.title.orEmpty(), trip.revision)
                            confirmed -> null
                            else -> editor
                        })
                    }
                }
            }
        }
    }

    private fun save() {
        val state = mutableState.value
        val draft = state.editor ?: return
        val currentScope = scope ?: return
        if (!state.ready || state.loading || draft.saving || !ShoppingText.valid(draft.text)) return
        mutableState.update { it.copy(editor = draft.copy(saving = true)) }
        saveJob = viewModelScope.launch {
            val result = repository.renameTrip(currentScope, tripId, ShoppingText.optional(draft.text), draft.revision)
            if (scope != currentScope) return@launch
            when (result) {
                is AppResult.Success -> {
                    mutableState.update { it.copy(editor = null) }
                    load()
                }
                is AppResult.Failure -> mutableState.update { it.copy(editor = draft.copy(saving = false, error = result.error.toUi())) }
            }
        }
    }
}
