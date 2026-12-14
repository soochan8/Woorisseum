package com.woorisseum.core.domain.transaction.capture

import com.woorisseum.core.domain.common.AppResult
import com.woorisseum.core.domain.transaction.card.RegisteredCard

enum class CapturedTransactionStatus { PURCHASE, CANCELLED, REFUND, PENDING, UNKNOWN }
enum class CapturedCurrency { KRW, OTHER, UNKNOWN }

/** 분석값은 확정 지출이 아니다. 비어 있거나 불명확한 값은 사용자가 보완한다. */
data class CapturedTransaction(
    val merchant: String?, val amountText: String?, val dateText: String?,
    val issuer: String?,
    /** 캡처 원문 끝번호. 873* 같은 4칸 마스크와 위치가 불명확한 3자리도 보존한다. */
    val lastFour: String?, val status: CapturedTransactionStatus,
    val currency: CapturedCurrency, val note: String?,
)
data class ExpenseCaptureAnalysis(val items: List<CapturedTransaction> = emptyList(), val truncated: Boolean = false, val recognizedText: String = "")

interface ExpenseCaptureRepository {
    /** 이미지 한 장을 기기 안에서 인식한다. 네트워크 전송·지출 저장은 하지 않는다. */
    suspend fun analyze(jpeg: ByteArray): AppResult<ExpenseCaptureAnalysis>
}

/** 표시용 별칭과 달리 식별에는 확인된 카드사 별칭만 사용한다. 유사 문자열 추정은 하지 않는다. */
fun canonicalCardIssuer(value: String?): String? {
    val key = value?.replace(Regex("\\s"), "")?.uppercase()?.removeSuffix("카드")?.takeIf { it.isNotBlank() } ?: return null
    return when (key) {
        "KB", "KB국민", "국민", "KOOKMIN" -> "KB국민"
        "NH", "NH농협", "농협" -> "NH농협"
        "IBK", "IBK기업", "기업", "기업은행" -> "IBK기업"
        "비씨", "BC" -> "BC"
        "SHINHAN", "신한" -> "신한"
        "SAMSUNG", "삼성" -> "삼성"
        "HYUNDAI", "현대" -> "현대"
        "LOTTE", "롯데" -> "롯데"
        "WOORI", "우리" -> "우리"
        "HANA", "하나" -> "하나"
        else -> key
    }
}

/** 보이는 자리만 대조한다. 3자리만 있으면 앞/뒤 어느 쪽인지 확정하지 않는다. */
fun matchesCapturedCardEnding(hint: String?, actual: String?): Boolean {
    if (hint == null || actual == null || !Regex("[0-9]{4}").matches(actual)) return false
    if (Regex("[0-9]{3}").matches(hint)) return actual.startsWith(hint) || actual.endsWith(hint)
    if (!Regex("[0-9*]{4}").matches(hint) || hint.none(Char::isDigit)) return false
    return hint.indices.all { hint[it] == '*' || hint[it] == actual[it] }
}

/** 카드사·3자리 이상 패턴으로 유일한 후보만 연결한다. 카드사가 없으면 완전한 4자리를 요구한다. */
fun CapturedTransaction.matchCard(cards: List<RegisteredCard>): RegisteredCard? {
    val issuerKey = canonicalCardIssuer(issuer)
    val hint = lastFour?.takeIf { it.length in 3..4 && it.count(Char::isDigit) >= 3 } ?: return null
    if (issuerKey == null && !Regex("[0-9]{4}").matches(hint)) return null
    return cards.filter { (issuerKey == null || canonicalCardIssuer(it.issuer) == issuerKey) && matchesCapturedCardEnding(hint, it.lastFour) && it.owner != null && it.kind != null }.singleOrNull()
}
