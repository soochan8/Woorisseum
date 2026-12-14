package com.woorisseum.core.data.transaction.card.material

import com.woorisseum.core.domain.transaction.card.material.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class TermSourceDto(val id: String, val label: String, val text: String, val photoId: String? = null, val url: String? = null)
@Serializable
internal data class ConditionDto(val id: String, val kind: String, val title: String, val details: String,
    val sourceId: String? = null, val evidence: String = "", val originalTitle: String = title, val originalDetails: String = details, val reviewed: Boolean = false)
@Serializable
internal data class TermsDto(val conditions: List<ConditionDto>, val sources: List<TermSourceDto>, val warnings: List<String> = emptyList(),
    val sourceLink: String = "", val sourcePhotoIds: List<String> = emptyList())
private val termsJson = Json { ignoreUnknownKeys = true }
internal fun decodeCardTerms(value: String): CardTerms = termsJson.decodeFromString<TermsDto>(value).let { dto ->
    CardTerms(dto.conditions.map { CardCondition(it.id, decodeKind(it.kind), it.title, it.details, it.sourceId, it.evidence, it.originalTitle, it.originalDetails, it.reviewed) },
        dto.sources.map { CardTermSource(it.id, it.label, it.text, it.photoId, it.url) }, dto.warnings, dto.sourceLink, dto.sourcePhotoIds)
}
internal fun encodeCardTerms(value: CardTerms): String = termsJson.encodeToString(TermsDto(value.conditions.map {
    ConditionDto(it.id, it.kind.name, it.title, it.details, it.sourceId, it.evidence, it.originalTitle, it.originalDetails, it.reviewed)
}, value.sources.map { TermSourceDto(it.id, it.label, it.text, it.photoId, it.url) }, value.warnings, value.sourceLink, value.sourcePhotoIds))

private fun decodeKind(value: String): CardConditionKind = try { CardConditionKind.valueOf(value) }
catch (error: IllegalArgumentException) { throw kotlinx.serialization.SerializationException("Invalid card condition kind", error) }
