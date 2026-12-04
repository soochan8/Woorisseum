package com.woorisseum.feature.transaction.card.material

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.tooling.preview.Preview
import com.woorisseum.core.designsystem.component.*
import com.woorisseum.core.designsystem.theme.WoorisseumSpacing
import com.woorisseum.core.designsystem.theme.WoorisseumTheme
import com.woorisseum.core.domain.transaction.card.material.CardMaterialLimits
import com.woorisseum.feature.transaction.resources.*
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CardMaterialScreen(state: CardMaterialUiState, onIntent: (CardMaterialIntent) -> Unit,
    onPickPhotos: () -> Unit, modifier: Modifier = Modifier) {
    val enabled = !state.busy && state.cardName.isNotEmpty() && state.error != MaterialError.NotFound
    Scaffold(modifier = modifier.imePadding(), contentWindowInsets = WindowInsets.safeDrawing,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { WoorisseumTopAppBar(
            title = { Text(stringResource(Res.string.card_material_title), style = MaterialTheme.typography.titleLarge) },
            navigationIcon = { WoorisseumTextButton(enabled = !state.isSaving,
                onClick = { onIntent(CardMaterialIntent.Back) }) { Text(stringResource(Res.string.expense_back)) } }) },
        bottomBar = { WoorisseumBottomActionBar {
            MaterialFeedback(state, onIntent)
            WoorisseumPrimaryButton(modifier = Modifier.fillMaxWidth(),
                enabled = enabled && state.hasChanges && state.error != MaterialError.Conflict,
                onClick = { onIntent(CardMaterialIntent.Save) }) {
                Text(stringResource(if (state.isSaving) Res.string.expense_saving else Res.string.card_material_save))
            }
        } },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
            .padding(horizontal = WoorisseumSpacing.screenHorizontal, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp)) {
            if (state.isLoading) CircularProgressIndicator()
            if (state.cardName.isNotEmpty()) Text(state.cardName, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(Res.string.card_material_description), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(Res.string.card_material_link_title), style = MaterialTheme.typography.titleSmall)
                WoorisseumTextField(value = state.link, enabled = enabled,
                    onValueChange = { onIntent(CardMaterialIntent.LinkChanged(it)) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                    placeholder = { Text(stringResource(Res.string.card_material_link_hint)) },
                    isError = state.error == MaterialError.Link,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done))
                Text(stringResource(Res.string.card_material_link_help), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(Res.string.card_material_photos_title, state.photos.size, CardMaterialLimits.PHOTO_COUNT),
                        style = MaterialTheme.typography.titleSmall)
                    WoorisseumTextButton(enabled = enabled && state.photos.size < CardMaterialLimits.PHOTO_COUNT,
                        onClick = onPickPhotos) { Text(stringResource(Res.string.card_material_add_photos)) }
                }
                if (state.photos.isEmpty()) Surface(modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Text(stringResource(Res.string.card_material_photos_empty), Modifier.padding(24.dp),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.photos.forEachIndexed { index, photo ->
                        val label = stringResource(Res.string.card_material_photo_number, index + 1)
                        Column(Modifier.width(96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.fillMaxWidth().height(120.dp).clip(MaterialTheme.shapes.small)
                                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                .clickable(enabled = !state.isSaving) { onIntent(CardMaterialIntent.ShowPhoto(photo.id)) },
                                contentAlignment = Alignment.Center) {
                                val bitmap = state.thumbnails[photo.id]
                                if (bitmap != null) Image(bitmap, label, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                else Text(stringResource(if (photo.id in state.unreadable) Res.string.card_material_photo_failed
                                    else Res.string.card_material_photo_loading), Modifier.padding(8.dp), style = MaterialTheme.typography.labelSmall)
                            }
                            Text(label, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelSmall)
                            WoorisseumTextButton(enabled = enabled,
                                onClick = { onIntent(CardMaterialIntent.RemovePhoto(photo.id)) }) {
                                Text(stringResource(Res.string.card_material_remove_photo))
                            }
                        }
                    }
                }
                Text(stringResource(Res.string.card_material_limits), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(stringResource(Res.string.card_material_local_notice), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)

        }
    }
    state.confirmation?.let { confirmation ->
        AlertDialog(onDismissRequest = { onIntent(CardMaterialIntent.CancelConfirmation) },
            title = { Text(stringResource(when (confirmation) {
                MaterialConfirmation.Exit -> Res.string.card_material_discard_title
                MaterialConfirmation.Reload -> Res.string.card_material_reload_title
                MaterialConfirmation.Clear -> Res.string.card_material_clear_title
            })) },
            text = { Text(stringResource(if (confirmation == MaterialConfirmation.Clear) Res.string.card_material_clear_description
                else Res.string.card_material_discard_description)) },
            confirmButton = { WoorisseumTextButton(onClick = { onIntent(CardMaterialIntent.Confirm) }) {
                Text(stringResource(if (confirmation == MaterialConfirmation.Clear) Res.string.card_material_clear_action
                    else Res.string.card_material_discard_action))
            } },
            dismissButton = { WoorisseumTextButton(onClick = { onIntent(CardMaterialIntent.CancelConfirmation) }) {
                Text(stringResource(Res.string.expense_cancel))
            } })
    }
    if (state.zoomId != null) Dialog(onDismissRequest = { onIntent(CardMaterialIntent.DismissPhoto) },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        var scale by remember(state.zoomId) { mutableFloatStateOf(1f) }
        var offset by remember(state.zoomId) { mutableStateOf(Offset.Zero) }
        val transform = rememberTransformableState { _, zoom, pan, _ ->
            scale = (scale * zoom).coerceIn(1f, 5f)
            offset = if (scale > 1f) offset + pan else Offset.Zero
        }
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
            WoorisseumTextButton(onClick = { onIntent(CardMaterialIntent.DismissPhoto) }) {
                Text(stringResource(Res.string.card_material_close_photo))
            }
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().transformable(transform), contentAlignment = Alignment.Center) {
                val bitmap = state.zoom
                if (bitmap != null) Image(bitmap, stringResource(Res.string.card_material_photo_preview),
                    Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y },
                    contentScale = ContentScale.Fit)
                else if (state.zoomFailed) Text(stringResource(Res.string.card_material_photo_failed))
                else CircularProgressIndicator()
            }
        }
    }
}


@Composable
private fun MaterialFeedback(state: CardMaterialUiState, onIntent: (CardMaterialIntent) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = if (state.saved || state.error != null || state.isImporting) 8.dp else 0.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (state.isImporting) Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(stringResource(Res.string.card_material_importing), style = MaterialTheme.typography.bodySmall)
                }
            if (state.saved) Text(stringResource(Res.string.card_material_saved), color = MaterialTheme.colorScheme.primary)
            state.error?.let { error ->
                Text(stringResource(when (error) {
                    MaterialError.Load -> Res.string.card_material_load_failed
                    MaterialError.Save -> Res.string.card_material_save_failed
                    MaterialError.Conflict -> Res.string.card_material_conflict
                    MaterialError.NotFound -> Res.string.card_not_found
                    MaterialError.Link -> Res.string.card_material_invalid_link
                    MaterialError.Import -> Res.string.card_material_import_failed
                    MaterialError.Count -> Res.string.card_material_count_limit
                    MaterialError.Size -> Res.string.card_material_size_limit
                    MaterialError.Preview -> Res.string.card_material_photo_failed
                }), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                if (error == MaterialError.Load || error == MaterialError.Conflict) WoorisseumTextButton(
                    enabled = !state.busy, onClick = { onIntent(CardMaterialIntent.Retry) }) { Text(stringResource(Res.string.card_retry)) }
            }
    }
}

@Preview(name = "카드 자료 · 입력", widthDp = 390, heightDp = 844, locale = "ko")
@Composable
private fun CardMaterialPreview() = WoorisseumTheme {
    CardMaterialScreen(CardMaterialUiState("preview", cardName = "생활비 카드", isLoading = false), {}, {})
}
