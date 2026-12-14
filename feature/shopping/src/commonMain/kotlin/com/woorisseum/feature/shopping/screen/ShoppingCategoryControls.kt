package com.woorisseum.feature.shopping.screen

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.woorisseum.core.designsystem.component.WoorisseumTextButton
import androidx.compose.ui.Alignment
import org.jetbrains.compose.resources.painterResource
import com.woorisseum.core.designsystem.component.WoorisseumFilterChip
import com.woorisseum.core.domain.shopping.ShoppingCategory
import com.woorisseum.core.domain.shopping.ShoppingCategoryDefinition
import com.woorisseum.feature.shopping.model.ShoppingCategoryFilter
import com.woorisseum.feature.shopping.model.ShoppingListUiIntent
import com.woorisseum.feature.shopping.resources.*
import org.jetbrains.compose.resources.stringResource

/** 빠른 추가와 수정 시트에서 같은 선택지를 사용한다. null로 분류를 해제할 수 있다. */
@Composable
internal fun ShoppingCategorySelector(value: ShoppingCategory?, categories: List<ShoppingCategoryDefinition> = emptyList(), onBeforeOpen: () -> Unit = {}, enabled: Boolean = true, onOpenChanged: (Boolean) -> Unit = {}, onSelect: (ShoppingCategory?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        WoorisseumTextButton(onClick = { onBeforeOpen(); expanded = true; onOpenChanged(true) }, enabled = enabled && categories.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(Res.string.shopping_category_selection, shoppingCategoryLabel(value, categories)), modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(painterResource(Res.drawable.shopping_chevron_down), contentDescription = null, modifier = Modifier.size(16.dp))
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false; onOpenChanged(false) }) {
            DropdownMenuItem(text = { Text(shoppingCategoryLabel(null)) },
                onClick = { expanded = false; onOpenChanged(false); onSelect(null) })
            categories.forEach { definition ->
                val category = definition.category
                DropdownMenuItem(text = { Text(shoppingCategoryLabel(category, categories)) },
                    onClick = { expanded = false; onOpenChanged(false); onSelect(category) })
            }
        }
    }
}

@Composable
internal fun ShoppingCategoryFilters(
    selected: ShoppingCategoryFilter,
    categories: List<ShoppingCategoryDefinition>,
    onBeforeOpen: () -> Unit = {},
    onSelect: (ShoppingCategoryFilter) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val options = listOf(
        ShoppingCategoryFilter.All to stringResource(Res.string.shopping_category_all),
        ShoppingCategoryFilter.Uncategorized to shoppingCategoryLabel(null),
    ) + categories.map { ShoppingCategoryFilter.Category(it.category) to it.name }
    val label = options.firstOrNull { it.first == selected }?.second
        ?: stringResource(Res.string.shopping_category_all)
    Box {
        WoorisseumFilterChip(selected = selected != ShoppingCategoryFilter.All,
            onClick = { onBeforeOpen(); expanded = true }, label = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(label, Modifier.widthIn(max = 240.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(painterResource(Res.drawable.shopping_chevron_down), null, Modifier.size(16.dp))
                }
            })
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false },
            modifier = Modifier.widthIn(min = 200.dp, max = 320.dp).heightIn(max = 320.dp)) {
            options.forEach { (filter, name) ->
                val isSelected = selected == filter
                DropdownMenuItem(text = { Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.semantics { this.selected = isSelected },
                    leadingIcon = { RadioButton(selected = isSelected, onClick = null) },
                    onClick = { expanded = false; onSelect(filter) })
            }
        }
    }
}

@Composable
internal fun shoppingCategoryLabel(category: ShoppingCategory?, categories: List<ShoppingCategoryDefinition> = emptyList()): String {
    categories.firstOrNull { it.category == category }?.let { return it.name }
    return defaultShoppingCategoryLabel(category)
}

/** 운영 기본값은 리소스로 한 번 전달하고 이후에는 ViewModel의 편집된 목록을 사용한다. */
@Composable
internal fun InitializeShoppingCategories(onIntent: (ShoppingListUiIntent) -> Unit) {
    val defaults = ShoppingCategory.defaults.map { ShoppingCategoryDefinition(it, defaultShoppingCategoryLabel(it)) }
    val reservedNames = setOf(stringResource(Res.string.shopping_category_all), stringResource(Res.string.shopping_category_none))
    LaunchedEffect(defaults, reservedNames) {
        onIntent(ShoppingListUiIntent.InitializeCategories(defaults, reservedNames))
    }
}

@Composable
private fun defaultShoppingCategoryLabel(category: ShoppingCategory?): String = stringResource(when (category) {
    ShoppingCategory.PRODUCE -> Res.string.shopping_category_produce
    ShoppingCategory.MEAT_AND_SEAFOOD -> Res.string.shopping_category_meat
    ShoppingCategory.DAIRY_AND_EGGS -> Res.string.shopping_category_dairy
    ShoppingCategory.PANTRY -> Res.string.shopping_category_pantry
    ShoppingCategory.HOUSEHOLD -> Res.string.shopping_category_household
    ShoppingCategory.OTHER -> Res.string.shopping_category_other
    else -> Res.string.shopping_category_none
})
