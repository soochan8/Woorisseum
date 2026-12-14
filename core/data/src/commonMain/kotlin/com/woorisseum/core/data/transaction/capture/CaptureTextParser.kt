package com.woorisseum.core.data.transaction.capture

import com.woorisseum.core.domain.transaction.capture.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import kotlin.time.Clock
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private val fullDate = Regex("""(?<!\d)(\d{4})\s*[년./-]\s*(\d{1,2})\s*[월./-]\s*(\d{1,2})\s*일?(?!\d)""")
private val monthDay = Regex("""(?<!\d)(\d{1,2})\s*[월./-]\s*(\d{1,2})\s*일?(?!\d)""")
private val yearMonth = Regex("""(?<!\d)(\d{4})\s*[년./-]\s*(\d{1,2})\s*월?(?![\d./-])""")
private val dayOnly = Regex("""(?<!\d)(\d{1,2})\s*일(?!시불)""")
private val time = Regex("""(?<!\d)\d{1,2}:\d{2}(?::\d{2})?(?!\d)""")
private val money = Regex("""(?<![\d.,])(?:[-−+]\s*)?(?:(?:₩|KRW)\s*)?(?:\d{1,3}(?:,\d{3})+(?:\s*원)?|\d+\s*원)(?![\d.,])|(?:USD|JPY|EUR|\$|¥|€)\s*\d+(?:[,.]\d+)*""", RegexOption.IGNORE_CASE)
private val issuer = Regex("""(?<![가-힣A-Za-z])(KB\s*국민|국민|신한|삼성|현대|롯데|우리|하나|NH\s*농협|농협|IBK\s*기업|기업은행|비씨|BC|카카오뱅크|케이뱅크|토스뱅크)\s*(?:카드)?(?![가-힣A-Za-z])""", RegexOption.IGNORE_CASE)
private val totals = Regex("합계|총\\s*(이용|사용|결제|금액|지출)|잔액|한도|실적|포인트|청구금액|결제예정금액|납부금액|이용금액합계")
private val metadata = Regex("일시불|할부|승인|취소|환불|카드|결제완료|정상|미정|대기")
private val chrome = Regex("^(이용내역|사용내역|승인내역|결제내역|전체|상세|조회|뒤로|금액|날짜|가맹점|사용처|카드사|통계|검색|이번달|지난달|더보기|확인|이용일시|이용일자|일자|기간|조회기간)$")

private data class TextRow(val pieces: List<CaptureTextLine>) {
    val text = pieces.sortedBy { it.left }.joinToString(" ") { it.text.trim() }
    val center = pieces.map { it.top + it.height / 2 }.average().toFloat()
    val height = pieces.maxOf { it.height }
}
private data class CardHint(val issuer: String?, val ending: String?)
private data class DateOwner(val anchor: Int, val header: Boolean)
private data class DateContext(val year: Int? = null, val month: Int? = null, val date: String? = null)
private data class Anchor(val index: Int, val token: String, val merchantIndex: Int, val merchant: String?, val uncertainAmount: Boolean = false)

/** 연도가 생략된 날짜는 기기 기준 올해로 보완한다. 명시된 연도와 실제 월·일은 보존한다. */
internal fun parseCaptureText(lines: List<CaptureTextLine>, defaultYear: Int = Clock.System.todayIn(TimeZone.currentSystemDefault()).year): ExpenseCaptureAnalysis {
    val rows = mutableListOf<TextRow>()
    val normalized = lines.map { it.copy(text = normalizeCaptureText(it.text)) }
    for (line in normalized.filter { it.text.isNotBlank() && it.height > 0 }.sortedBy { it.top + it.height / 2 }) {
        val previous = rows.lastOrNull()
        val overlap = previous?.let { min(it.pieces.maxOf { p -> p.top + p.height }, line.top + line.height) - max(it.pieces.minOf { p -> p.top }, line.top) } ?: 0f
        if (previous != null && overlap >= min(previous.height, line.height) * 0.3f &&
            abs(previous.center - (line.top + line.height / 2)) <= max(previous.height, line.height) * 0.75f) {
            rows[rows.lastIndex] = TextRow(previous.pieces + line)
        } else rows += TextRow(listOf(line))
    }
    val hasAmountHeader = rows.any { Regex("금액|원화|단위.*원").containsMatchIn(it.text) }
    val globalWon = rows.any { Regex("원화|단위\\s*[:：]?\\s*원|금액\\s*\\(?원\\)?").containsMatchIn(it.text) }
    val anchors = mutableListOf<Anchor>()
    for ((index, row) in rows.withIndex()) {
        if (totals.containsMatchIn(row.text.replace(" ", ""))) continue
        val tokens = money.findAll(row.text).toList()
        val bare = if (tokens.isEmpty() && hasAmountHeader && issuer.find(row.text) == null) row.pieces.lastOrNull()?.takeIf {
            it.left > 0.5f && Regex("[0-9]{3,19}").matches(it.text.trim())
        }?.text?.trim() else null
        // 예: '5,500원'을 '5,5002'로 읽은 경우. 숫자를 임의로 잘라 보정하지 않고 확인 후보로 남긴다.
        val uncertain = if (tokens.isEmpty() && bare == null) Regex("(?<![0-9,])[0-9]{1,3}(?:,[0-9]{3})+[0-9A-Za-z가-힣](?![0-9,])").find(row.text)?.value else null
        val token = tokens.singleOrNull()?.value ?: bare ?: uncertain ?: if (tokens.size > 1) tokens.first().value else continue
        var merchantIndex = index
        val merchantSource = when { bare != null -> row.text.trimEnd().removeSuffix(bare); uncertain != null -> row.text.replace(uncertain, " "); else -> row.text }
        var merchant = merchantText(merchantSource)
        if (merchant == null) {
            val previousAnchor = anchors.lastOrNull()?.index ?: -1
            for (look in index - 1 downTo max(previousAnchor + 1, index - 2)) {
                if (merchantText(rows[look].text) != null && !isMetadata(rows[look].text)) {
                    merchant = merchantText(rows[look].text); merchantIndex = look; break
                }
            }
        }
        // 금액만 있는 헤더는 거래로 만들지 않는다. 날짜가 가까이 명시된 경우에만 미입력 후보를 남긴다.
        if (merchant == null && (index == 0 || rows.subList(max(0, index - 2), index + 1).none { dateFragment(it.text) })) continue
        anchors += Anchor(index, token, merchantIndex, merchant, uncertain != null)
    }
    if (anchors.isEmpty()) return ExpenseCaptureAnalysis()
    fun isSectionHeader(index: Int): Boolean {
        val row = rows[index]
        if (cardHint(row.text) == null || merchantText(row.text) != null) return false
        if (index < anchors.first().merchantIndex) return true
        val previous = rows.getOrNull(index - 1) ?: return true
        val gap = row.pieces.minOf { it.top } - previous.pieces.maxOf { it.top + it.height }
        return gap >= row.height * 0.75f && rows.getOrNull(index + 1)?.let { dateFragment(it.text) } == true
    }
    val allHints = rows.mapNotNull { cardHint(it.text) }
    val uniqueIssuer = allHints.map { it.issuer }.distinct().singleOrNull()
    val headerHints = rows.take(anchors.first().merchantIndex).mapNotNull { cardHint(it.text) }
    val header = headerHints.distinct().singleOrNull()?.takeIf { it.issuer == uniqueIssuer }
    // 날짜가 거래 위/아래 어느 쪽에 있든 가장 가까운 거래에 연결한다.
    // 날짜만 있는 앞쪽 구분선은 다음 거래들의 공통 날짜로 유지한다.
    val owners = rows.indices.filter { hasDayDate(rows[it].text) }.associateWith { index ->
        val exact = anchors.indexOfFirst { index in it.merchantIndex..it.index }
        if (exact >= 0) DateOwner(exact, false) else {
            val previous = anchors.indexOfLast { it.index < index }
            val next = anchors.indexOfFirst { it.merchantIndex > index }
            val before = previous.takeIf { it >= 0 }?.let { abs(rows[anchors[it].index].center - rows[index].center) } ?: Float.MAX_VALUE
            val after = next.takeIf { it >= 0 }?.let { abs(rows[anchors[it].merchantIndex].center - rows[index].center) } ?: Float.MAX_VALUE
            val following = next >= 0 && after < before
            DateOwner(if (following) next else previous, following && isDateHeading(rows[index].text))
        }
    }
    var context = DateContext(year = defaultYear)
    var sectionCard: CardHint? = null
    var sourceDate: String? = null
    var scanned = 0
    val items = anchors.take(30).mapIndexed { position, anchor ->
        while (scanned <= anchor.index) {
            val row = rows[scanned]
            if (owners[scanned]?.header == true || !hasDayDate(row.text) && dateFragment(row.text)) {
                context = updateDate(row.text, context)
                sourceDate = row.text
            }
            val hint = cardHint(row.text)
            if (hint != null && isSectionHeader(scanned)) sectionCard = hint
            scanned++
        }
        val nextStart = anchors.getOrNull(position + 1)?.merchantIndex ?: rows.size
        var end = nextStart
        for (i in anchor.index + 1 until nextStart) {
            val dateOwner = owners[i]
            if (isSectionHeader(i) || dateOwner != null && (dateOwner.header || dateOwner.anchor != position) ||
                !isMetadata(rows[i].text)) { end = i; break }
        }
        val band = rows.subList(anchor.merchantIndex, max(anchor.index + 1, end)).map { it.text }
        val localDates = owners.filterValues { !it.header && it.anchor == position }.keys.sorted()
        val dates = localDates.map { updateDate(rows[it].text, context.copy(date = null)).date }.distinct()
        val transactionDate = if (localDates.isEmpty()) context.date else dates.singleOrNull()
        val dateSource = if (localDates.isEmpty()) listOfNotNull(sourceDate) else localDates.map { rows[it].text }
        val text = band.joinToString(" ")
        val inline = cardHint(rows[anchor.index].text)
        val hints = band.mapNotNull(::cardHint).distinct()
        val local = inline ?: hints.singleOrNull()
        // 카드가 섞인 경우 불명확한 직전 행의 카드를 다음 거래에 넘기지 않는다.
        val card = local ?: sectionCard ?: header
        val currency = when {
            Regex("USD|JPY|EUR|\\$|¥|€", RegexOption.IGNORE_CASE).containsMatchIn(anchor.token) -> CapturedCurrency.OTHER
            globalWon || Regex("원|₩|KRW", RegexOption.IGNORE_CASE).containsMatchIn(anchor.token) -> CapturedCurrency.KRW
            else -> CapturedCurrency.UNKNOWN
        }
        val tokenCount = money.findAll(rows[anchor.index].text).count()
        val amount = anchor.token.filter(Char::isDigit).takeIf { currency != CapturedCurrency.OTHER && !anchor.uncertainAmount && tokenCount <= 1 && it.toLongOrNull()?.let { v -> v > 0 } == true }
        val status = when {
            "취소" in text -> CapturedTransactionStatus.CANCELLED
            "환불" in text -> CapturedTransactionStatus.REFUND
            Regex("대기|미승인|승인예정").containsMatchIn(text) -> CapturedTransactionStatus.PENDING
            Regex("일시불|정상|승인완료|결제완료").containsMatchIn(text) && !anchor.token.trimStart().startsWith("-") && !anchor.token.contains('−') -> CapturedTransactionStatus.PURCHASE
            else -> CapturedTransactionStatus.UNKNOWN
        }
        if (inline != null && sectionCard != null && inline != sectionCard) sectionCard = null
        CapturedTransaction(anchor.merchant, amount, transactionDate, card?.issuer, card?.ending, status, currency,
            (dateSource + band).distinct().joinToString("\n").take(500))
    }
    return ExpenseCaptureAnalysis(items, truncated = anchors.size > 30)
}

private fun cardHint(text: String): CardHint? {
    val issuers = issuer.findAll(text).mapNotNull { canonicalCardIssuer(it.groupValues[1]) }.distinct().toList()
    if (issuers.size > 1) return null
    val name = issuers.singleOrNull()
    val excluded = (fullDate.findAll(text) + yearMonth.findAll(text) + monthDay.findAll(text) + money.findAll(text) +
        time.findAll(text) + Regex("승인번호\\s*[:：]?\\s*[0-9]+").findAll(text)).map { it.range }.toList()
    val masked = Regex("(?<![0-9*])(?:[0-9*]\\s*){4}(?![0-9*])").findAll(text)
        .map { it.value.filterNot(Char::isWhitespace) }.filter { '*' in it && it.any(Char::isDigit) }.distinct().toList()
    val trailing = Regex("[*]{2,}\\s*([0-9]{4})(?![0-9])").find(text)?.groupValues?.get(1)
    val hasContext = name != null || Regex("본인|가족|카드번호|끝번호|끝\\s*자리").containsMatchIn(text)
    val digits = if (hasContext) Regex("(?<![0-9])([0-9]{4})(?![0-9*])").findAll(text)
        .filter { match -> excluded.none { match.range.first in it } }.map { it.value }.distinct().toList().singleOrNull() else null
    val short = Regex("(?:본인|가족|카드번호|끝번호)\\s*[:：]?\\s*([0-9]{3})(?![0-9*])").find(text)?.groupValues?.get(1)
    val ending = trailing ?: masked.singleOrNull() ?: digits ?: short
    return if (name != null || ending != null) CardHint(name, ending) else null
}

private fun normalizeCaptureText(text: String): String = buildString {
    for (c in text) append(when (c) {
        in '０'..'９' -> '0' + (c - '０')
        '．' -> '.'; '／' -> '/'; '－', '–', '−' -> '-'
        '＊', '●', '✱', '×' -> '*'
        else -> c
    })
}
private fun compactDate(text: String): MatchResult? = if (time.containsMatchIn(text) || Regex("일자|날짜|거래일|이용일").containsMatchIn(text))
    Regex("(?<![0-9])((?:19|20)[0-9]{2})([0-9]{2})([0-9]{2})(?![0-9])").find(text).takeUnless { "승인번호" in text } else null
private fun hasDayDate(text: String): Boolean = fullDate.containsMatchIn(text) || compactDate(text) != null ||
    monthDay.findAll(text).any { it.groupValues[1].toInt() in 1..12 && it.groupValues[2].toInt() in 1..31 } || dayOnly.containsMatchIn(text)
private fun isDateHeading(text: String): Boolean {
    var remainder = text
    for (regex in listOf(fullDate, monthDay, dayOnly)) remainder = regex.replace(remainder, " ")
    remainder = Regex("(?:월|화|수|목|금|토|일)요일|(?i:Monday|Tuesday|Wednesday|Thursday|Friday|Saturday|Sunday|Mon|Tue|Wed|Thu|Fri|Sat|Sun)|[0-9]+\\s*건").replace(remainder, " ")
    return remainder.trim(' ', '.', '/', '-', '(', ')', '·', '월', '화', '수', '목', '금', '토', '일').isEmpty()
}
private val monthOnly = Regex("^\\s*([0-9]{1,2})\\s*월\\s*$")
private fun dateFragment(text: String): Boolean = hasDayDate(text) || yearMonth.containsMatchIn(text) ||
    monthOnly.matches(text) || Regex("^\\s*[0-9]{4}년\\s*$").matches(text)

private fun updateDate(text: String, previous: DateContext): DateContext {
    compactDate(text)?.let { match ->
        val y = match.groupValues[1].toInt(); val m = match.groupValues[2].toInt(); val d = match.groupValues[3].toInt()
        return DateContext(y, m, makeDate(y, m, d))
    }
    Regex("^\\s*([0-9]{4})년\\s*$").find(text)?.let { return DateContext(year = it.groupValues[1].toInt()) }
    fullDate.find(text)?.let { match ->
        val y = match.groupValues[1].toInt(); val m = match.groupValues[2].toInt(); val d = match.groupValues[3].toInt()
        return DateContext(y, m, makeDate(y, m, d))
    }
    yearMonth.find(text)?.let { match ->
        val y = match.groupValues[1].toInt(); val m = match.groupValues[2].toInt()
        if (m in 1..12) return DateContext(y, m, null)
    }
    monthOnly.find(text)?.let {
        val m = it.groupValues[1].toInt()
        if (m in 1..12) return DateContext(previous.year, m, null)
    }
    monthDay.findAll(text).firstOrNull { it.groupValues[1].toInt() in 1..12 && it.groupValues[2].toInt() in 1..31 }?.let {
        val m = it.groupValues[1].toInt(); val d = it.groupValues[2].toInt()
        return DateContext(previous.year, m, previous.year?.let { year -> makeDate(year, m, d) })
    }
    dayOnly.find(text)?.let {
        val d = it.groupValues[1].toInt()
        if (d in 1..31 && previous.month != null) return previous.copy(date = previous.year?.let { y -> makeDate(y, previous.month, d) })
    }
    return previous
}
private fun makeDate(year: Int, month: Int, day: Int): String? = try { LocalDate(year, month, day).toString() } catch (_: IllegalArgumentException) { null }
private fun isMetadata(text: String): Boolean = cardHint(text) != null || metadata.containsMatchIn(text) ||
    dateFragment(text) || time.matches(text.trim()) || chrome.matches(text.replace(" ", ""))

private fun merchantText(text: String): String? {
    if (totals.containsMatchIn(text.replace(" ", ""))) return null
    var value = text
    for (regex in listOf(fullDate, yearMonth, monthDay, dayOnly, time, money)) value = regex.replace(value, " ")
    issuer.find(text)?.let {
        value = issuer.replace(value, " ")
        value = Regex("[*●•xX-]*\\s*[0-9]{4}(?![0-9])").replace(value, " ")
    }
    value = Regex("(?<![가-힣])(?:일시불|[0-9]+개월|할부|승인완료|결제완료|정상|취소|환불|승인대기|미승인|승인번호\\s*[0-9]+|승인)(?![가-힣])").replace(value, " ")
    value = Regex("\\s+").replace(value, " ").trim(' ', '|', '·', '/', '-')
    if (value.isBlank() || chrome.matches(value.replace(" ", "")) || value.none { it.isLetter() }) return null
    return value
}
