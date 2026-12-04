package com.woorisseum.feature.transaction.screen

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.random.Random
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.woorisseum.core.designsystem.theme.WoorisseumSpacing
import com.woorisseum.feature.transaction.model.ExpenseComparisonPersonUiModel
import com.woorisseum.feature.transaction.model.ExpenseComparisonUiModel
import com.woorisseum.feature.transaction.resources.*
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.stringArrayResource
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.roundToInt

/** 월 전체 비교 영역이다. 사용자별 정보가 없으면 이모지 후보를 소개하고 실제 금액을 만들지 않는다. */
@Composable
internal fun ExpenseComparisonSection(comparison: ExpenseComparisonUiModel?, modifier: Modifier = Modifier, overflow: Boolean = false) {
    Column(modifier.fillMaxWidth().padding(horizontal = WoorisseumSpacing.screenHorizontal)
        .padding(top = 4.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(Res.string.expense_comparison_title), style = MaterialTheme.typography.titleMedium)
        if (overflow) {
            Text(stringResource(Res.string.expense_comparison_overflow), style = MaterialTheme.typography.bodySmall)
        } else if (comparison == null) {
            BouncingEmojiPrompt()
        } else {
            val missingName = stringResource(Res.string.expense_spender_profile_missing)
            ExpenseComparisonChart(comparison.copy(
                first = comparison.first.copy(name = comparison.first.name.ifBlank { missingName }),
                second = comparison.second.copy(name = comparison.second.name.ifBlank { missingName })))
            Text(stringResource(Res.string.expense_comparison_local), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (comparison.excludedCount > 0) Text(stringResource(Res.string.expense_comparison_excluded,
                comparison.excludedCount, comparison.excludedAmountText?.let { stringResource(Res.string.expense_amount_won, it) } ?: stringResource(Res.string.expense_total_overflow)),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** 장식용 모션은 화면 안에서만 관리하고, 화면을 벗어나면 중단한다. */
@Composable
private fun BouncingEmojiPrompt() {
    val emojis = stringArrayResource(Res.array.expense_comparison_emoji_candidates)
    val phases = remember(emojis) { List(emojis.size) { Animatable(0f) } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val jumpHeight = with(LocalDensity.current) { 10.dp.toPx() }
    LaunchedEffect(lifecycle, phases) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            phases.forEach { it.snapTo(0f) }
            if (currentCoroutineContext()[MotionDurationScale]?.scaleFactor == 0f) return@repeatOnLifecycle
            coroutineScope {
                phases.forEach { phase ->
                    launch {
                        // 각 이모지가 독립적으로 쉬고 점프한다. 화면상 순서와 시작 시점을 연결하지 않는다.
                        while (isActive) {
                            delay(Random.nextLong(400L, 2400L))
                            if (currentCoroutineContext()[MotionDurationScale]?.scaleFactor == 0f) break
                            phase.animateTo(1f, tween(Random.nextInt(420, 720), easing = LinearEasing))
                            phase.snapTo(0f)
                        }
                    }
                }
            }
        }
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowRow(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp).clearAndSetSemantics {},
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            emojis.forEachIndexed { index, emoji ->
                Text(emoji, fontSize = 32.sp, lineHeight = 44.sp,
                    modifier = Modifier.graphicsLayer {
                        // 한 주기 안에 짧게 점프한 뒤 쉰다. 측정 크기는 바꾸지 않아 목록이 흔들리지 않는다.
                        val progress = phases[index].value
                        translationY = -jumpHeight * sin(PI * progress).toFloat()
                    })
            }
        }
        Text(stringResource(Res.string.expense_comparison_emoji_title),
            style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        Text(stringResource(Res.string.expense_comparison_emoji_description),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center)
    }
}

/** 눈금 없이 같은 바닥에서 막대 높이만 비교하며, 이모지 아래에 총액을 표시한다. */
@Composable
private fun ExpenseComparisonChart(comparison: ExpenseComparisonUiModel) {
    val description = stringResource(Res.string.expense_comparison_description,
        comparison.first.name, comparison.first.amountText, comparison.second.name, comparison.second.amountText)
    Layout(
        modifier = Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = description },
        content = {
            PersonLabel(comparison.first)
            PersonLabel(comparison.second)
            ComparisonBar(MaterialTheme.colorScheme.primaryContainer)
            ComparisonBar(MaterialTheme.colorScheme.primaryContainer)
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val slotWidth = width / 2
        val gap = 12.dp.roundToPx()
        val textLimit = (slotWidth - gap).coerceAtLeast(0)
        val labels = (0..1).map { measurables[it].measure(Constraints(maxWidth = textLimit)) }
        val fractions = listOf(comparison.first.heightFraction, comparison.second.heightFraction)
        // 두 사람 모두 0원이면 막대용 빈 공간을 남기지 않는다.
        val plotHeight = if (fractions.any { it > 0f }) 120.dp.roundToPx() else 0
        val baseline = labels.maxOf { it.height } + plotHeight + gap
        val barWidth = minOf(56.dp.roundToPx(), (slotWidth * 0.42f).roundToInt())
        val bars = (2..3).mapIndexed { index, child ->
            measurables[child].measure(Constraints.fixed(
                barWidth, (plotHeight * fractions[index]).roundToInt()))
        }
        layout(width, baseline) {
            bars.forEachIndexed { index, bar ->
                val centerX = slotWidth * index + slotWidth / 2
                val barTop = baseline - bar.height
                bar.placeRelative(centerX - bar.width / 2, barTop)
                labels[index].placeRelative(centerX - labels[index].width / 2,
                    barTop - gap - labels[index].height)
            }
        }
    }
}

@Composable
private fun PersonLabel(person: ExpenseComparisonPersonUiModel) {
    Column(horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(person.emoji, fontSize = 32.sp, lineHeight = 40.sp)
        Text(stringResource(Res.string.expense_amount_won, person.amountText),
            style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
    }
}

@Composable
private fun ComparisonBar(color: Color) {
    Box(Modifier.background(color, RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp)))
}
