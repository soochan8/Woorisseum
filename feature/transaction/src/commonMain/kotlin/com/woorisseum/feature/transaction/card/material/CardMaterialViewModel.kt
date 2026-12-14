package com.woorisseum.feature.transaction.card.material

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.woorisseum.core.domain.common.*
import com.woorisseum.core.domain.transaction.card.CardRepository
import com.woorisseum.core.domain.transaction.card.material.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlin.uuid.Uuid

internal enum class MaterialError { Load, Save, Conflict, NotFound, Link, Import, Count, Size, Preview, Review }
internal enum class MaterialConfirmation { Exit, Reload, Clear }
internal data class CardMaterialUiState(
    val cardId: String, val cardName: String = "", val link: String = "",
    val photos: List<CardMaterialPhoto> = emptyList(),
    val thumbnails: Map<String, ImageBitmap> = emptyMap(), val unreadable: Set<String> = emptySet(),
    val terms: CardTerms? = null,
    val isLoading: Boolean = true, val isImporting: Boolean = false, val isSaving: Boolean = false,
    val hasChanges: Boolean = false, val saved: Boolean = false, val finished: Boolean = false,
    val error: MaterialError? = null, val confirmation: MaterialConfirmation? = null,
    val zoomId: String? = null, val zoom: ImageBitmap? = null, val zoomFailed: Boolean = false,
) { val busy get() = isLoading || isImporting || isSaving }
internal sealed interface CardMaterialIntent {
    data class LinkChanged(val value: String) : CardMaterialIntent
    data class PhotosPicked(val sources: List<CardPhotoSource>) : CardMaterialIntent
    data object PickerFailed : CardMaterialIntent
    data class RemovePhoto(val id: String) : CardMaterialIntent
    data class ShowPhoto(val id: String) : CardMaterialIntent
    data object DismissPhoto : CardMaterialIntent
    data object AddCondition : CardMaterialIntent
    data class EditCondition(val id: String, val title: String? = null, val details: String? = null, val kind: CardConditionKind? = null) : CardMaterialIntent
    data class ReviewCondition(val id: String, val reviewed: Boolean) : CardMaterialIntent
    data class RemoveCondition(val id: String) : CardMaterialIntent
    data object Save : CardMaterialIntent
    data object Retry : CardMaterialIntent
    data object Back : CardMaterialIntent
    data object Confirm : CardMaterialIntent
    data object CancelConfirmation : CardMaterialIntent
}

/** 자료·조건 입력·검토·저장 전이를 소유한다. 검토하지 않은 조건은 확정 저장하지 않는다. */
internal class CardMaterialViewModel(private val cardId: String, private val cards: CardRepository,
    private val repository: CardMaterialRepository) : ViewModel() {
    private val sessionId = Uuid.random().toString()
    private var original = CardMaterialDraft(cardId)
    private var loaded = false
    private var loadJob: Job? = null
    private var importJob: Job? = null
    private var zoomJob: Job? = null
    private var exitJob: Job? = null
    private val _state = MutableStateFlow(CardMaterialUiState(cardId))
    val uiState = _state.asStateFlow()
    init { load() }

    private fun present(state: CardMaterialUiState) = state.copy(hasChanges = loaded &&
        (state.link.trim() != original.link || state.photos != original.photos || state.terms != original.terms))
    private fun load() {
        loadJob?.cancel()
        _state.update { it.copy(isLoading = true, error = null, confirmation = null, saved = false) }
        loadJob = viewModelScope.launch {
            repository.discardSession(sessionId)
            val cardResult = cards.observeCards().first()
            val card = (cardResult as? AppResult.Success)?.data?.firstOrNull { it.id == cardId }
            if (card == null) {
                _state.update { it.copy(isLoading = false, error = if (cardResult is AppResult.Failure) MaterialError.Load else MaterialError.NotFound) }
                return@launch
            }
            when (val result = repository.load(cardId)) {
                is AppResult.Failure -> _state.update { it.copy(isLoading = false, error = result.error.toMaterialError(MaterialError.Load)) }
                is AppResult.Success -> {
                    original = result.data; loaded = true
                    _state.value = CardMaterialUiState(cardId, card.alias, original.link, original.photos, terms = original.terms, isLoading = false)
                    original.photos.forEach { photo ->
                        val bitmap = readBitmap(photo.id, 384)
                        _state.update { state -> if (state.photos.none { it.id == photo.id }) state
                            else if (bitmap != null) state.copy(thumbnails = state.thumbnails + (photo.id to bitmap))
                            else state.copy(unreadable = state.unreadable + photo.id) }
                    }
                }
            }
        }
    }
    fun onIntent(intent: CardMaterialIntent) {
        val state = _state.value
        if (state.finished) return
        when (intent) {
            CardMaterialIntent.Back -> {
                if (state.isSaving) return
                if (state.hasChanges || state.isImporting) _state.update { it.copy(confirmation = MaterialConfirmation.Exit) }
                else exit()
            }
            CardMaterialIntent.CancelConfirmation -> _state.update { it.copy(confirmation = null) }
            CardMaterialIntent.Confirm -> when (state.confirmation) {
                MaterialConfirmation.Exit -> exit()
                MaterialConfirmation.Reload -> load()
                MaterialConfirmation.Clear -> save()
                null -> Unit
            }
            CardMaterialIntent.Retry -> if (!state.busy) {
                if (state.hasChanges) _state.update { it.copy(confirmation = MaterialConfirmation.Reload) } else load()
            }
            CardMaterialIntent.PickerFailed -> _state.update { it.copy(error = MaterialError.Import) }
            is CardMaterialIntent.LinkChanged -> if (!state.busy && loaded) _state.update {
                present(it.copy(link = intent.value, saved = false, error = it.error?.takeIf { e -> e == MaterialError.Conflict }))
            }
            is CardMaterialIntent.PhotosPicked -> if (!state.busy && loaded && intent.sources.isNotEmpty()) import(intent.sources)
            is CardMaterialIntent.RemovePhoto -> if (!state.busy && loaded) _state.update {
                present(it.copy(photos = it.photos.filterNot { photo -> photo.id == intent.id },
                    thumbnails = it.thumbnails - intent.id, unreadable = it.unreadable - intent.id, saved = false,
                    error = it.error?.takeIf { e -> e == MaterialError.Conflict }))
            }
            is CardMaterialIntent.ShowPhoto -> {
                if (state.photos.none { it.id == intent.id }) return
                zoomJob?.cancel()
                _state.update { it.copy(zoomId = intent.id, zoom = null, zoomFailed = false) }
                zoomJob = viewModelScope.launch {
                    val bitmap = readBitmap(intent.id, 1600)
                    _state.update { if (it.zoomId == intent.id) it.copy(zoom = bitmap, zoomFailed = bitmap == null) else it }
                }
            }
            CardMaterialIntent.DismissPhoto -> {
                zoomJob?.cancel(); _state.update { it.copy(zoomId = null, zoom = null, zoomFailed = false) }
            }
            CardMaterialIntent.AddCondition -> if (!state.busy && loaded) _state.update {
                val terms = it.terms ?: CardTerms(emptyList(), emptyList())
                if (terms.conditions.size >= 60) it else present(it.copy(saved = false, error = null, terms = terms.copy(conditions = terms.conditions +
                    CardCondition(Uuid.random().toString(), CardConditionKind.BENEFIT, "", "", originalTitle = "", originalDetails = ""))))
            }
            is CardMaterialIntent.EditCondition -> changeCondition(intent.id) { it.copy(title = intent.title?.take(100) ?: it.title,
                details = intent.details?.take(2000) ?: it.details, kind = intent.kind ?: it.kind, reviewed = false) }
            is CardMaterialIntent.ReviewCondition -> changeCondition(intent.id) {
                it.copy(reviewed = intent.reviewed && it.title.isNotBlank() && it.details.isNotBlank())
            }
            is CardMaterialIntent.RemoveCondition -> if (!state.busy) _state.update {
                present(it.copy(terms = it.terms?.let { terms -> terms.copy(conditions = terms.conditions.filterNot { condition -> condition.id == intent.id }) }, saved = false, error = null))
            }
            CardMaterialIntent.Save -> {
                if (state.busy || !state.hasChanges || state.error == MaterialError.Conflict) return
                if (!isValidCardMaterialLink(state.link.trim())) { _state.update { it.copy(error = MaterialError.Link) }; return }
                if (state.terms?.isValidForSave() == false) { _state.update { it.copy(error = MaterialError.Review) }; return }
                if (state.link.isBlank() && state.photos.isEmpty() && (original.link.isNotBlank() || original.photos.isNotEmpty())) {
                    _state.update { it.copy(confirmation = MaterialConfirmation.Clear) }
                } else save()
            }
        }
    }
    private fun changeCondition(id: String, update: (CardCondition) -> CardCondition) {
        if (_state.value.busy || !loaded) return
        _state.update { state -> present(state.copy(saved = false, error = null, terms = state.terms?.let { terms ->
            terms.copy(conditions = terms.conditions.map { if (it.id == id) update(it) else it })
        })) }
    }
    private fun import(sources: List<CardPhotoSource>) {
        _state.update { it.copy(isImporting = true, saved = false, error = null) }
        importJob = viewModelScope.launch {
            try {
                for (source in sources) {
                    if (_state.value.photos.size >= CardMaterialLimits.PHOTO_COUNT) {
                        _state.update { it.copy(error = MaterialError.Count) }; break
                    }
                    try {
                        val input = source.read()
                        val total = _state.value.photos.sumOf { it.byteCount } + input.bytes.size.toLong()
                        if (input.bytes.size.toLong() > CardMaterialLimits.PHOTO_BYTES || total > CardMaterialLimits.TOTAL_BYTES) {
                            _state.update { it.copy(error = MaterialError.Size) }; continue
                        }
                        val thumbnail = withContext(Dispatchers.Default) { decodeMaterialImage(input.bytes, 384) }
                        if (thumbnail == null) { _state.update { it.copy(error = MaterialError.Import) }; continue }
                        when (val staged = repository.stagePhoto(cardId, sessionId, input)) {
                            is AppResult.Failure -> _state.update { it.copy(error = staged.error.toMaterialError(MaterialError.Import)) }
                            is AppResult.Success -> _state.update {
                                present(it.copy(photos = it.photos + staged.data, thumbnails = it.thumbnails + (staged.data.id to thumbnail)))
                            }
                        }
                    } catch (error: PhotoReadException) {
                        _state.update { it.copy(error = if (error.reason == PhotoReadFailure.TooLarge) MaterialError.Size else MaterialError.Import) }
                    }
                }
            } finally { _state.update { it.copy(isImporting = false) } }
        }
    }
    private fun save() {
        val state = _state.value
        _state.update { it.copy(isSaving = true, confirmation = null, error = null) }
        viewModelScope.launch {
            when (val result = repository.save(original.copy(link = state.link.trim(), photos = state.photos, terms = state.terms), sessionId)) {
                is AppResult.Failure -> _state.update { it.copy(isSaving = false, error = result.error.toMaterialError(MaterialError.Save)) }
                is AppResult.Success -> {
                    original = result.data
                    repository.discardSession(sessionId)
                    _state.update { it.copy(link = original.link, isSaving = false, hasChanges = false, saved = true) }
                }
            }
        }
    }
    private fun exit() {
        if (exitJob?.isActive == true) return
        exitJob = viewModelScope.launch {
            importJob?.cancelAndJoin(); zoomJob?.cancelAndJoin(); loadJob?.cancelAndJoin()
            repository.discardSession(sessionId)
            _state.update { it.copy(finished = true, confirmation = null) }
        }
    }
    private suspend fun readBitmap(id: String, limit: Int): ImageBitmap? = when (val result = repository.readPhoto(id)) {
        is AppResult.Failure -> null
        is AppResult.Success -> withContext(Dispatchers.Default) { decodeMaterialImage(result.data, limit) }
    }
}
private fun AppError.toMaterialError(fallback: MaterialError) = when (this) {
    AppError.NotFound -> MaterialError.NotFound
    AppError.Conflict -> MaterialError.Conflict
    else -> fallback
}
