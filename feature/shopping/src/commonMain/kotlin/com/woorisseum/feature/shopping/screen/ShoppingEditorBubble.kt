package com.woorisseum.feature.shopping.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.woorisseum.core.domain.household.ProfileEmoji
import com.woorisseum.core.domain.shopping.ShoppingEditingField
import com.woorisseum.feature.shopping.model.ShoppingCollaboratorUiModel
import com.woorisseum.feature.shopping.resources.*
import org.jetbrains.compose.resources.stringResource

/** 목록에서는 같은 제목 줄에, 입력칸에서는 고정된 상단 여백에 배치한다. */
@Composable
internal fun ShoppingEditorBubble(user: ShoppingCollaboratorUiModel, modifier: Modifier = Modifier, compact: Boolean = false) {
    val outline = MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
    val background = MaterialTheme.colorScheme.surface
    val description = stringResource(Res.string.shopping_presence_editing_description, user.displayName)
    Column(modifier.semantics { stateDescription = description }.widthIn(max = if (compact) 120.dp else 160.dp), horizontalAlignment = Alignment.End) {
        Surface(shape = RoundedCornerShape(12.dp), color = background, border = BorderStroke(1.dp, outline)) {
            Text(stringResource(Res.string.shopping_presence_person, stringResource(user.emoji.shoppingEmojiGlyph()), user.displayName),
                Modifier.padding(horizontal = if (compact) 8.dp else 10.dp, vertical = if (compact) 2.dp else 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = if (compact) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
        }
        Canvas(Modifier.padding(end = 12.dp).size(width = 9.dp, height = 6.dp)) {
            val tail = Path().apply { moveTo(0f, 0f); lineTo(size.width, size.height); lineTo(size.width, 0f); close() }
            drawPath(tail, background)
            drawPath(Path().apply { moveTo(0f, 0f); lineTo(size.width, size.height); lineTo(size.width, 0f) }, outline, style = Stroke(1.dp.toPx()))
        }
    }
}

@Composable
internal fun ShoppingPresenceField(users: List<ShoppingCollaboratorUiModel>, field: ShoppingEditingField, content: @Composable () -> Unit) {
    val editors = users.filter { it.field == field }
    // 일정한 여백 안에 겹쳐 표시한다. 다른 칸으로 이동해도 폼의 높이·스크롤 위치를 바꾸지 않는다.
    Box(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Box(Modifier.fillMaxWidth()) { content() }
        editors.firstOrNull()?.let { user ->
            ShoppingEditorBubble(user, Modifier.align(Alignment.TopEnd).offset(y = (-12).dp)
                .padding(end = 8.dp).widthIn(max = 120.dp), compact = true)
        }
    }
}

internal fun ProfileEmoji.shoppingEmojiGlyph() = when (this) {
    ProfileEmoji.Cat -> Res.string.shopping_emoji_cat
    ProfileEmoji.Dog -> Res.string.shopping_emoji_dog
    ProfileEmoji.Rabbit -> Res.string.shopping_emoji_rabbit
    ProfileEmoji.Bear -> Res.string.shopping_emoji_bear
    ProfileEmoji.Fox -> Res.string.shopping_emoji_fox
    ProfileEmoji.Panda -> Res.string.shopping_emoji_panda
    ProfileEmoji.Frog -> Res.string.shopping_emoji_frog
    ProfileEmoji.Penguin -> Res.string.shopping_emoji_penguin
}
