package com.woorisseum.feature.shopping.receipt

import androidx.compose.runtime.*
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.*
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import com.woorisseum.core.designsystem.media.*
import com.woorisseum.core.domain.shopping.receipt.ShoppingReceiptLimits
import com.woorisseum.feature.shopping.model.ShoppingListUiIntent
import com.woorisseum.feature.shopping.screen.InitializeShoppingCategories
import com.woorisseum.feature.shopping.screen.ObserveShoppingLifecycle
import com.woorisseum.feature.shopping.viewmodel.ShoppingListViewModel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

/** 공통 Route는 플랫폼 사진 선택·촬영을 연결하고 확인·저장은 ViewModel에 전달한다. */
@Composable
fun ShoppingReceiptRoute(tripId: String?, onBack: () -> Unit, onSaved: (String) -> Unit, viewModelStoreOwner: ViewModelStoreOwner) {
    val list: ShoppingListViewModel = koinViewModel(viewModelStoreOwner = viewModelStoreOwner)
    val viewModel: ShoppingReceiptViewModel = koinViewModel(parameters = { parametersOf(tripId) })
    InitializeShoppingCategories(list::onIntent)
    ObserveShoppingLifecycle(list, showPresence = false)
    val source by list.uiState.collectAsStateWithLifecycle()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    com.woorisseum.core.designsystem.lifecycle.NetworkRecoveryEffect(viewModel) {
        val current = viewModel.uiState.value
        if (tripId != null && current.rows.isEmpty() && !current.pending && !current.saving && !current.analyzing)
            viewModel.onIntent(ShoppingReceiptIntent.Retry)
    }
    LaunchedEffect(source.scope, source.categoriesInitialized, source.isLoading, source.loadError) {
        viewModel.updateContext(source.scope, source.categoriesInitialized && !source.isLoading && source.loadError == null, source.loadError)
    }
    val picker = rememberPhotoPicker(onPicked = { viewModel.onIntent(ShoppingReceiptIntent.Picked(it)) },
        onFailure = { viewModel.onIntent(ShoppingReceiptIntent.PhotoFailed) }, maxImages = ShoppingReceiptLimits.PHOTOS)
    val camera = rememberPhotoCamera(onPicked = { photo -> photo?.let { viewModel.onIntent(ShoppingReceiptIntent.Picked(listOf(it))) } },
        onFailure = { viewModel.onIntent(ShoppingReceiptIntent.PhotoFailed) })
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val back by rememberUpdatedState(onBack)
    val saved by rememberUpdatedState(onSaved)
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            viewModel.uiState.map { it.finishedTripId to it.exit }.distinctUntilChanged().collect { (id, exit) ->
                if (id != null) saved(id) else if (exit) back()
            }
        }
    }
    NavigationBackHandler(state = rememberNavigationEventState(NavigationEventInfo.None), onBackCompleted = { viewModel.onIntent(ShoppingReceiptIntent.Back) })
    ShoppingReceiptScreen(state, onIntent = { intent ->
        if (intent == ShoppingReceiptIntent.Retry && source.loadError != null) list.onIntent(ShoppingListUiIntent.Retry)
        else viewModel.onIntent(intent)
    }, onCamera = camera, onPhotos = { picker(ShoppingReceiptLimits.PHOTOS) })
}
