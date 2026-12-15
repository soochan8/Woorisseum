package com.woorisseum.core.data.shopping.receipt

import com.woorisseum.core.data.transaction.capture.CaptureTextLine
import com.woorisseum.core.domain.shopping.ShoppingText
import com.woorisseum.core.domain.shopping.receipt.*
import kotlinx.datetime.LocalDate
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private val number = Regex("""(?<![\p{L}\d.,])[-−]?\s*(?:₩\s*)?(?:\d{1,3}(?:,\d{3})+|\d+)(?:\s*원)?(?![\p{L}\d.,])""")
private val excluded = Regex("사업자|등록번호|대표자|전화|TEL|주소|카드|승인|가맹점번호|단말기|영수증번호|거래번호|회원|고객|포인트|적립|공급가|부가세|과세|면세|부가가치|할인|거스름|받은돈|현금영수증|바코드|판매원|담당|매장번호|일시불|취소|반품|환불", RegexOption.IGNORE_CASE)
private val heading = Regex("상품명|품명|품목명|단가.*수량|수량.*금액")
private val summary = Regex("""^(?:합\s*계(?:\s*금액)?|총\s*액|총\s*금액|결제\s*금액|결제\s*합계|받을\s*금액|지불\s*금액|청구\s*금액|매출\s*합계)\s*[:：]?\s*(?=[0-9₩-]|$)""")
private val payment = Regex("""^(?:현금|신용|체크|계좌|결제수단|지불수단)(?:\s|[:：]|$)""")
private val letters = Regex("[가-힣A-Za-z]")
private data class ReceiptRow(val text: String, val center: Float, val height: Float, val parts: List<CaptureTextLine>)

/** 좌표로 행을 묶고 품목·금액 영역만 추출한다. 결제·회원·카드 메타데이터는 후보에 넣지 않는다. */
internal fun parseReceiptText(lines: List<CaptureTextLine>, currentYear: Int): ShoppingReceiptAnalysis {
    val rows = mutableListOf<ReceiptRow>()
    for (line in lines.filter { it.height > 0 && it.text.isNotBlank() }.sortedBy { it.top + it.height / 2 }) {
        val center = line.top + line.height / 2
        val previous = rows.lastOrNull()
        if (previous != null && abs(previous.center - center) < min(previous.height, line.height) * 0.55f) {
            val parts = previous.parts + line
            rows[rows.lastIndex] = ReceiptRow(parts.sortedBy { it.left }.joinToString(" ") { it.text.trim() },
                previous.center, max(previous.height, line.height), parts)
        } else rows += ReceiptRow(line.text.trim(), center, line.height, listOf(line))
    }
    val texts = rows.map { it.text.replace('，', ',').replace('：', ':') }
    val date = texts.firstNotNullOfOrNull { receiptDate(it, currentYear) }
    val header = texts.indexOfFirst { heading.containsMatchIn(it) }
    val merchant = texts.take(if (header >= 0) header else 5).firstOrNull {
        letters.containsMatchIn(it) && !excluded.containsMatchIn(it) && !heading.containsMatchIn(it) &&
            !summary.containsMatchIn(it) && receiptDate(it, currentYear) == null &&
            !Regex("영수증|재출력|구매내역|전자전표|고객용|교환|반품|환영|감사").containsMatchIn(it) &&
            ShoppingText.valid(it, true) && number.findAll(it).none()
    }?.let(ShoppingText::normalize)
    val totals = texts.mapIndexedNotNull { index, text ->
        if (!summary.containsMatchIn(text)) null else {
            val values = number.findAll(text).mapNotNull { receiptMoney(it.value) }.toList()
            val next = texts.getOrNull(index + 1)?.takeIf { !letters.containsMatchIn(it) }?.let { number.findAll(it).mapNotNull { n -> receiptMoney(n.value) }.lastOrNull() }
            (values.lastOrNull() ?: next)?.let { (if (Regex("결제|받을|지불").containsMatchIn(text)) 2 else 1) to it }
        }
    }
    val total = totals.maxOfOrNull { it.first }?.let { rank -> totals.filter { it.first == rank }.map { it.second }.distinct().singleOrNull() }
    val items = mutableListOf<RecognizedReceiptItem>()
    var pendingName: String? = null
    var inItems = header < 0
    for (text in texts) {
        if (heading.containsMatchIn(text)) { inItems = true; pendingName = null; continue }
        if (!inItems) continue
        if (summary.containsMatchIn(text)) break
        if (excluded.containsMatchIn(text) || payment.containsMatchIn(text) || receiptDate(text, currentYear) != null || Regex("\\d{1,2}:\\d{2}").containsMatchIn(text)) {
            pendingName = null; continue
        }
        if (text.count { it == '*' } >= 3 || Regex("(?:\\d[ -]?){13,19}").matches(text.trim())) { pendingName = null; continue }
        val numbers = number.findAll(text).toList()
        val price = numbers.lastOrNull()?.let { receiptMoney(it.value) }
        var name = if (numbers.isNotEmpty()) text.take(numbers.last().range.first).trim() else text
        // 품목 앞의 순번·상품코드와 단가·수량을 이름에서 분리한다.
        name = name.replace(Regex("^\\s*(?:\\d{1,3}\\s+)?(?:\\d{8,14}\\s+)?"), "")
        val firstNumericColumn = number.find(name)?.range?.first
        if (firstNumericColumn != null && firstNumericColumn > 0) name = name.take(firstNumericColumn)
        name = name.trim().trimStart('*', '#').trim()
        if (!letters.containsMatchIn(name)) name = pendingName.orEmpty()
        if (price == null) {
            pendingName = name.takeIf { numbers.isEmpty() && letters.containsMatchIn(it) && ShoppingText.valid(it, true) }
            continue
        }
        if (ShoppingText.valid(name, true) && letters.containsMatchIn(name) && !excluded.containsMatchIn(name)) {
            items += RecognizedReceiptItem(ShoppingText.normalize(name), price)
        }
        pendingName = null
    }
    return ShoppingReceiptAnalysis(merchant, date, total, items.take(ShoppingReceiptLimits.ITEMS), items.size > ShoppingReceiptLimits.ITEMS)
}

private fun receiptMoney(value: String): Long? = value.replace(Regex("[\\s,₩원]"), "").toLongOrNull()?.takeIf { it in 0..ShoppingReceiptLimits.MONEY }
internal fun receiptDate(text: String, year: Int): LocalDate? {
    val patterns = listOf(
        Regex("(?<!\\d)(\\d{4})\\s*[년./-]\\s*(\\d{1,2})\\s*[월./-]\\s*(\\d{1,2})\\s*일?(?!\\d)") to 4,
        Regex("(?<!\\d)(\\d{2})[./-](\\d{1,2})[./-](\\d{1,2})(?!\\d)") to 2,
        Regex("(?<!\\d)(20\\d{2})(\\d{2})(\\d{2})(?!\\d)") to 4,
    )
    for ((regex, digits) in patterns) for (match in regex.findAll(text)) {
        val y = match.groupValues[1].toInt() + if (digits == 2) 2000 else 0
        try { return LocalDate(y, match.groupValues[2].toInt(), match.groupValues[3].toInt()) } catch (_: IllegalArgumentException) { }
    }
    val match = Regex("(?<![\\d./-])(\\d{1,2})\\s*[월./-]\\s*(\\d{1,2})\\s*일?(?![\\d./-])").find(text) ?: return null
    return try { LocalDate(year, match.groupValues[1].toInt(), match.groupValues[2].toInt()) } catch (_: IllegalArgumentException) { null }
}
