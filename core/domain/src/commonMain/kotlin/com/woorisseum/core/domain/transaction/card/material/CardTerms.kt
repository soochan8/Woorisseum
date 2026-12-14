package com.woorisseum.core.domain.transaction.card.material


/** 자동 계산식이 아닌, 원문과 함께 사용자가 검토하는 카드 조건이다. */
enum class CardConditionKind { PERFORMANCE, PERFORMANCE_EXCLUSION, BENEFIT, BENEFIT_EXCLUSION, PERIOD, OTHER }
data class CardTermSource(val id: String, val label: String, val text: String, val photoId: String? = null, val url: String? = null)
data class CardCondition(
    val id: String, val kind: CardConditionKind, val title: String, val details: String,
    val sourceId: String? = null, val evidence: String = "",
    val originalTitle: String = title, val originalDetails: String = details,
    val reviewed: Boolean = false,
)
data class CardTerms(
    val conditions: List<CardCondition>, val sources: List<CardTermSource>,
    val warnings: List<String> = emptyList(), val sourceLink: String = "", val sourcePhotoIds: List<String> = emptyList(),
)
/** AI 초안·수정은 확인 전까지 저장할 수 없다. 빈 목록은 명시적인 조건 삭제를 허용한다. */
fun CardTerms.isValidForSave(): Boolean = conditions.size <= 60 && conditions.map { it.id }.distinct().size == conditions.size &&
    sources.size <= 11 && sources.map { it.id }.distinct().size == sources.size && sources.all { it.text.length <= 20000 } &&
    conditions.all { it.reviewed && it.title.isNotBlank() && it.title.length <= 100 && it.details.isNotBlank() && it.details.length <= 2000 &&
        it.evidence.length <= 2000 && it.originalTitle.length <= 100 && it.originalDetails.length <= 2000 &&
        (it.sourceId == null || sources.any { source -> source.id == it.sourceId }) }
