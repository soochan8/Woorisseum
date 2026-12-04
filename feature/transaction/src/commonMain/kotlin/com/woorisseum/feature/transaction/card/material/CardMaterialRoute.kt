package com.woorisseum.feature.transaction.card.material

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.*
import androidx.lifecycle.repeatOnLifecycle
import com.woorisseum.core.domain.transaction.card.material.CardMaterialLimits
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
fun CardMaterialRoute(cardId: String, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val viewModel: CardMaterialViewModel = koinViewModel(parameters = { parametersOf(cardId) })
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val currentBack by rememberUpdatedState(onBack)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val picker = rememberCardPhotoPicker(
        onPicked = { viewModel.onIntent(CardMaterialIntent.PhotosPicked(it)) },
        onFailure = { viewModel.onIntent(CardMaterialIntent.PickerFailed) })
    NavigationBackHandler(state = rememberNavigationEventState(NavigationEventInfo.None),
        onBackCompleted = { viewModel.onIntent(CardMaterialIntent.Back) })
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            viewModel.uiState.map { it.finished }.distinctUntilChanged().collect { if (it) currentBack() }
        }
    }
    CardMaterialScreen(state, viewModel::onIntent,
        onPickPhotos = { picker(CardMaterialLimits.PHOTO_COUNT - state.photos.size) }, modifier)
}
