package com.woorisseum.core.domain.transaction.card.material

import com.woorisseum.core.domain.common.AppResult

/** 원본은 저장소가 관리한다. 화면·DB에 플랫폼 갤러리 URI를 노출하지 않는다. */
data class CardMaterialPhoto(val id: String, val name: String, val mimeType: String, val byteCount: Long)
data class CardMaterialDraft(val cardId: String, val link: String = "", val photos: List<CardMaterialPhoto> = emptyList(), val revision: Long = 0, val terms: CardTerms? = null)
data class CardPhotoInput(val bytes: ByteArray, val name: String, val mimeType: String)

object CardMaterialLimits {
    const val PHOTO_COUNT = 10
    const val PHOTO_BYTES = 20L * 1024 * 1024
    const val TOTAL_BYTES = 100L * 1024 * 1024
}

/** 주소 형식만 확인한다. 페이지 요청·AI 분석은 자료 저장과 별개의 작업이다. */
fun isValidCardMaterialLink(link: String): Boolean = link.isEmpty() ||
    Regex("^https?://[^\\s/:?#@]+(?::[0-9]{1,5})?(?:[/?#][^\\s]*)?$", RegexOption.IGNORE_CASE).matches(link)

interface CardMaterialRepository {
    suspend fun load(cardId: String): AppResult<CardMaterialDraft>
    suspend fun stagePhoto(cardId: String, sessionId: String, input: CardPhotoInput): AppResult<CardMaterialPhoto>
    suspend fun readPhoto(photoId: String): AppResult<ByteArray>
    /** 같은 버전을 읽은 초안만 저장한다. 실패 시 이전 자료는 보존한다. */
    suspend fun save(draft: CardMaterialDraft, sessionId: String): AppResult<CardMaterialDraft>
    suspend fun discardSession(sessionId: String)
}
