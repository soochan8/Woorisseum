package com.woorisseum.feature.transaction.capture

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.*
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import com.woorisseum.feature.transaction.card.material.rememberCardPhotoPicker
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.datetime.LocalDate
import org.koin.compose.viewmodel.koinViewModel

@Composable
fun ExpenseCaptureRoute(onBack: () -> Unit, onSaved: (LocalDate) -> Unit, onOpenCards: () -> Unit, modifier: Modifier = Modifier) {
    val viewModel: ExpenseCaptureViewModel = koinViewModel()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    com.woorisseum.core.designsystem.lifecycle.NetworkRecoveryEffect(viewModel) { viewModel.onIntent(ExpenseCaptureIntent.RefreshCards) }
    val currentBack by rememberUpdatedState(onBack)
    val currentSaved by rememberUpdatedState(onSaved)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var refreshOnReturn by remember { mutableStateOf(false) }
    val picker = rememberCardPhotoPicker(onPicked = { sources ->
        if (sources.isNotEmpty()) viewModel.onIntent(ExpenseCaptureIntent.Picked(sources))
        else if (viewModel.uiState.value.rows.isEmpty()) viewModel.onIntent(ExpenseCaptureIntent.Back)
    }, onFailure = { viewModel.onIntent(ExpenseCaptureIntent.PickerFailed) })
    var openedPicker by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(viewModel) {
        if (!openedPicker) {
            openedPicker = true
            picker(MAX_CAPTURE_PHOTOS)
        }
    }
    NavigationBackHandler(state = rememberNavigationEventState(NavigationEventInfo.None), onBackCompleted = { viewModel.onIntent(ExpenseCaptureIntent.Back) })
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (refreshOnReturn) { refreshOnReturn = false; viewModel.onIntent(ExpenseCaptureIntent.RefreshCards) }
            viewModel.uiState.map { it.finished }.distinctUntilChanged().collect { finished ->
                if (finished) {
                    val latest = viewModel.uiState.value.rows.filter { it.saved }.mapNotNull { parseDate(it.date) }.maxOrNull()
                    if (latest == null) currentBack() else currentSaved(latest)
                }
            }
        }
    }
    ExpenseCaptureScreen(state, viewModel::onIntent, onPick = { picker(MAX_CAPTURE_PHOTOS) }, onCards = { refreshOnReturn = true; onOpenCards() }, modifier = modifier)
}
