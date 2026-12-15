package com.woorisseum.network

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.*
import androidx.lifecycle.repeatOnLifecycle
import com.woorisseum.core.designsystem.component.WoorisseumPrimaryButton
import com.woorisseum.core.designsystem.lifecycle.LocalNetworkRecovery
import com.woorisseum.resources.*
import kotlinx.coroutines.awaitCancellation
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel

/** 내비게이션·입력 화면을 교체하지 않고 전체 화면을 덮어 초안과 back stack을 유지한다. */
@Composable
internal fun AppNetworkRoute(content: @Composable () -> Unit) {
    val model: AppNetworkViewModel = koinViewModel()
    val state by model.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    LaunchedEffect(model, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            model.onIntent(AppNetworkIntent.Monitoring(true))
            try { awaitCancellation() } finally { model.onIntent(AppNetworkIntent.Monitoring(false)) }
        }
    }
    LaunchedEffect(state.blocked) { if (state.blocked) { keyboard?.hide(); focus.clearFocus() } }
    CompositionLocalProvider(LocalNetworkRecovery provides state.recovery) {
        content()
        if (state.blocked) Dialog(onDismissRequest = {}, properties = DialogProperties(
            dismissOnBackPress = false, dismissOnClickOutside = false, usePlatformDefaultWidth = false,
        )) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Text(stringResource(Res.string.network_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(Res.string.network_message), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(28.dp))
                    if (state.checking) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    else WoorisseumPrimaryButton(onClick = { model.onIntent(AppNetworkIntent.Check) }) { Text(stringResource(Res.string.network_check)) }
                }
            }
        }
    }
}
