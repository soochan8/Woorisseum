package com.woorisseum.feature.transaction.card.material

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.woorisseum.core.designsystem.component.*
import com.woorisseum.core.domain.transaction.card.material.*
import com.woorisseum.feature.transaction.resources.*
import org.jetbrains.compose.resources.stringResource

/** 조건 내용과 원문을 함께 확인한다. 금액·한도·예외를 계산식으로 임의 변환하지 않는다. */
@Composable
internal fun CardTermsReview(state: CardMaterialUiState, onIntent: (CardMaterialIntent) -> Unit) {
    val terms = state.terms ?: return
    var sourceId by remember { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(Res.string.card_terms_title), style = MaterialTheme.typography.titleMedium)
        if (terms.sourceLink != state.link.trim() || terms.sourcePhotoIds != state.photos.map { it.id })
            Text(stringResource(Res.string.card_terms_sources_changed), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        terms.warnings.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        if (terms.conditions.isEmpty()) Text(stringResource(Res.string.card_terms_empty), style = MaterialTheme.typography.bodyMedium)
        terms.conditions.forEach { condition ->
            key(condition.id) {
                var editing by remember { mutableStateOf(condition.title.isBlank()) }
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(condition.title.ifBlank { stringResource(Res.string.card_terms_new) }, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            WoorisseumTextButton(enabled = !state.busy, onClick = { editing = !editing }) {
                                Text(stringResource(if (editing) Res.string.card_terms_fold else Res.string.capture_edit))
                            }
                        }
                        if (editing) {
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CardConditionKind.entries.forEach { kind ->
                                    WoorisseumFilterChip(selected = kind == condition.kind, enabled = !state.busy,
                                        onClick = { onIntent(CardMaterialIntent.EditCondition(condition.id, kind = kind)) }, label = { Text(conditionKindLabel(kind)) })
                                }
                            }
                            WoorisseumTextField(condition.title, { onIntent(CardMaterialIntent.EditCondition(condition.id, title = it)) },
                                label = { Text(stringResource(Res.string.card_terms_name)) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth())
                            WoorisseumTextField(condition.details, { onIntent(CardMaterialIntent.EditCondition(condition.id, details = it)) },
                                label = { Text(stringResource(Res.string.card_terms_details)) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth(), minLines = 3)
                            if (condition.originalDetails.isNotBlank() && (condition.details != condition.originalDetails || condition.title != condition.originalTitle)) {
                                Text(stringResource(Res.string.card_terms_original_analysis), style = MaterialTheme.typography.labelSmall)
                                SelectionContainer { Text(condition.originalTitle + "\n" + condition.originalDetails, style = MaterialTheme.typography.bodySmall) }
                            }
                        } else Text(condition.details, style = MaterialTheme.typography.bodyMedium)
                        if (condition.sourceId != null) WoorisseumTextButton(onClick = { sourceId = condition.sourceId }) {
                            Text(stringResource(Res.string.card_terms_evidence))
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            WoorisseumTextButton(enabled = !state.busy, onClick = { onIntent(CardMaterialIntent.RemoveCondition(condition.id)) }) {
                                Text(stringResource(Res.string.card_material_remove_photo))
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(condition.reviewed, enabled = !state.busy && condition.title.isNotBlank() && condition.details.isNotBlank(),
                                    onCheckedChange = { onIntent(CardMaterialIntent.ReviewCondition(condition.id, it)) })
                                Text(stringResource(Res.string.card_terms_reviewed), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
        }
        WoorisseumTextButton(enabled = !state.busy && terms.conditions.size < 60, onClick = { onIntent(CardMaterialIntent.AddCondition) }) {
            Text(stringResource(Res.string.card_terms_add))
        }
    }
    terms.sources.firstOrNull { it.id == sourceId }?.let { source ->
        AlertDialog(onDismissRequest = { sourceId = null }, title = { Text(source.label) },
            text = { SelectionContainer { Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                terms.conditions.filter { it.sourceId == source.id }.map { it.evidence }.distinct().forEach {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                }
                source.url?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Text(source.text, style = MaterialTheme.typography.bodySmall)
            } } },
            confirmButton = { WoorisseumTextButton(onClick = { sourceId = null }) { Text(stringResource(Res.string.capture_done)) } },
            dismissButton = { if (source.photoId != null && state.photos.any { it.id == source.photoId }) WoorisseumTextButton(onClick = {
                sourceId = null; source.photoId?.let { onIntent(CardMaterialIntent.ShowPhoto(it)) }
            }) { Text(stringResource(Res.string.capture_view_original)) } })
    }
}

@Composable
private fun conditionKindLabel(kind: CardConditionKind): String = stringResource(when (kind) {
    CardConditionKind.PERFORMANCE -> Res.string.card_terms_performance
    CardConditionKind.PERFORMANCE_EXCLUSION -> Res.string.card_terms_performance_exclusion
    CardConditionKind.BENEFIT -> Res.string.card_terms_benefit
    CardConditionKind.BENEFIT_EXCLUSION -> Res.string.card_terms_benefit_exclusion
    CardConditionKind.PERIOD -> Res.string.card_terms_period
    CardConditionKind.OTHER -> Res.string.card_terms_other
})
