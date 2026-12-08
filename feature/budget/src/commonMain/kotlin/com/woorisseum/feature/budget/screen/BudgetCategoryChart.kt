package com.woorisseum.feature.budget.screen

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.woorisseum.core.domain.transaction.model.ExpenseCategory
import com.woorisseum.feature.budget.model.BudgetCategoryUiModel
import com.woorisseum.feature.budget.model.BudgetSummaryUiModel
import com.woorisseum.feature.budget.resources.*
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** 그래프와 범례의 색을 통일하고 아이콘과 이름으로도 분류를 구분한다. */
@Composable
private fun categoryColor(category: ExpenseCategory): Color {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    return when (category) {
        ExpenseCategory.FIXED -> if (dark) Color(0xFF8CBCEB) else Color(0xFF66A7DF)
        ExpenseCategory.VARIABLE -> if (dark) Color(0xFF84CBC2) else Color(0xFF5AA99F)
        ExpenseCategory.IMPULSE -> if (dark) Color(0xFFF0A7B0) else Color(0xFFD98B99)
    }
}

@Composable
private fun categoryName(category: ExpenseCategory): String = stringResource(
    when (category) {
        ExpenseCategory.FIXED -> Res.string.budget_category_fixed
        ExpenseCategory.VARIABLE -> Res.string.budget_category_variable
        ExpenseCategory.IMPULSE -> Res.string.budget_category_impulse
    },
)

@Composable
private fun CategoryIcon(category: ExpenseCategory, modifier: Modifier = Modifier) {
    Icon(
        painter = painterResource(when (category) {
            ExpenseCategory.FIXED -> Res.drawable.budget_fixed
            ExpenseCategory.VARIABLE -> Res.drawable.budget_variable
            ExpenseCategory.IMPULSE -> Res.drawable.budget_impulse
        }),
        contentDescription = null,
        modifier = modifier.size(20.dp),
    )
}

@Composable
private fun categoryAmount(item: BudgetCategoryUiModel): String = item.amountText?.let {
    stringResource(Res.string.budget_won, it)
} ?: stringResource(if (item.amountOverflow) Res.string.budget_overflow else Res.string.budget_waiting)

/** 금액과 순위는 Mapper의 표시 모델을 사용하고, 여기서는 도형의 배치만 계산한다. */
@Composable
internal fun BudgetCategoryChart(
    summary: BudgetSummaryUiModel,
    monthNumber: Int,
    modifier: Modifier = Modifier,
    onCategory: (ExpenseCategory) -> Unit,
) {
    val colors = summary.categories.map { categoryColor(it.category) }
    val weights = summary.categories.map { if (summary.totalOverflow) 0f else it.progress.coerceIn(0f, 1f) }
    val weightSum = weights.sum()
    val largest = summary.categories.filter { it.isLargest }
    val chartDescription = summary.categories.map { "${categoryName(it.category)}: ${categoryAmount(it)}" }.joinToString(", ")
    val trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)

    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            stringResource(Res.string.budget_chart_month_total, monthNumber),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            summary.spentAmountText?.let { stringResource(Res.string.budget_won, it) }
                ?: stringResource(if (summary.totalOverflow) Res.string.budget_overflow else Res.string.budget_waiting),
            style = MaterialTheme.typography.headlineLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp),
        )
        BoxWithConstraints(
            Modifier.widthIn(max = 320.dp).fillMaxWidth().aspectRatio(1f),
            contentAlignment = Alignment.Center,
        ) {
            // 아이콘이 화면 밖으로 나가지 않도록 원 둘레에 여백을 확보한다.
            val radius = (maxWidth / 2 - 56.dp).coerceAtLeast(1.dp)
            val strokeWidth = 34.dp
            Canvas(Modifier.fillMaxSize().semantics { contentDescription = chartDescription }) {
                val r = radius.toPx()
                val origin = Offset(size.width / 2 - r, size.height / 2 - r)
                val diameter = Size(r * 2, r * 2)
                drawArc(trackColor, 0f, 360f, false, origin, diameter, style = Stroke(strokeWidth.toPx()))
                if (weightSum > 0f) {
                    var start = -90f
                    weights.forEachIndexed { index, weight ->
                        if (weight > 0f) {
                            val sweep = 360f * weight / weightSum
                            val gap = if (weights.count { it > 0f } > 1) min(3f, sweep / 4) else 0f
                            drawArc(colors[index], start + gap / 2, sweep - gap, false, origin, diameter,
                                style = Stroke(strokeWidth.toPx()))
                            start += sweep
                        }
                    }
                }
            }
            var start = -90f
            summary.categories.forEachIndexed { index, item ->
                val share = if (weightSum > 0f) weights[index] / weightSum else 0f
                val angle = (start + share * 180f) * PI / 180
                start += share * 360f
                // 작은 구간은 라벨 충돌을 피하고 아래 범례에서 비율을 표시한다.
                if (share >= 0.14f) {
                    val itemDescription = "${categoryName(item.category)}: ${categoryAmount(item)}"
                    if (share < 0.999f) {
                        Text(
                            stringResource(Res.string.budget_chart_share, item.sharePercentText.orEmpty()),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.offset(x = radius * cos(angle).toFloat(), y = radius * sin(angle).toFloat())
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.94f), RoundedCornerShape(12.dp))
                                .padding(horizontal = 6.dp, vertical = 3.dp),
                        )
                    }
                    Surface(
                        onClick = { onCategory(item.category) },
                        shape = CircleShape,
                        color = colors[index].copy(alpha = 0.15f),
                        contentColor = colors[index],
                        modifier = Modifier.offset(
                            x = (radius + 34.dp) * cos(angle).toFloat(),
                            y = (radius + 34.dp) * sin(angle).toFloat(),
                        ).semantics { contentDescription = itemDescription },
                    ) { Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { CategoryIcon(item.category) } }
                }
            }
            Column(
                Modifier.widthIn(max = 145.dp).padding(horizontal = 4.dp).then(
                    if (largest.size == 1) Modifier.clickable(role = Role.Button) { onCategory(largest.single().category) }
                    else Modifier,
                ),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (largest.isNotEmpty()) {
                    Text(stringResource(if (largest.size > 1) Res.string.budget_chart_tied else Res.string.budget_chart_largest),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(largest.map { categoryName(it.category) }.joinToString(" · "),
                        style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                    Text(stringResource(Res.string.budget_chart_share, largest.first().sharePercentText.orEmpty()),
                        style = MaterialTheme.typography.headlineSmall, color = categoryColor(largest.first().category))
                } else {
                    Text(stringResource(when {
                        summary.totalOverflow -> Res.string.budget_overflow
                        summary.spentAmountText == null -> Res.string.budget_waiting
                        else -> Res.string.budget_chart_empty
                    }), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(Res.string.budget_chart_ranking), style = MaterialTheme.typography.titleSmall)
        }
        summary.categories.forEach { item ->
            CategorySpendingRow(item, onCategory)
        }
        Text(stringResource(Res.string.budget_category_open_hint), style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 12.dp))
    }
}

@Composable
private fun CategorySpendingRow(item: BudgetCategoryUiModel, onCategory: (ExpenseCategory) -> Unit) {
    val color = categoryColor(item.category)
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button) { onCategory(item.category) }
            .heightIn(min = 76.dp).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(shape = CircleShape, color = color.copy(alpha = 0.15f), contentColor = color) {
            Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { CategoryIcon(item.category) }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(categoryName(item.category), style = MaterialTheme.typography.bodyLarge)
            // 짧은 막대도 원과 동일한 비율을 사용한다. 작은 비중을 부풀리지 않는다.
            Box(Modifier.fillMaxWidth().height(4.dp).background(MaterialTheme.colorScheme.outlineVariant, CircleShape)) {
                Box(Modifier.fillMaxWidth(item.progress.coerceIn(0f, 1f)).height(4.dp).background(color, CircleShape))
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(categoryAmount(item), style = MaterialTheme.typography.titleSmall)
            item.sharePercentText?.let {
                Text(stringResource(Res.string.budget_chart_share, it), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Icon(painterResource(Res.drawable.budget_chevron_right), null, Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
