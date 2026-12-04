package com.woorisseum.feature.transaction.model

import com.woorisseum.core.domain.household.ProfileEmoji

internal fun ProfileEmoji?.expenseGlyph(): String = when (this) {
    ProfileEmoji.Cat -> "🐱"
    ProfileEmoji.Dog -> "🐶"
    ProfileEmoji.Rabbit -> "🐰"
    ProfileEmoji.Bear -> "🐻"
    ProfileEmoji.Fox -> "🦊"
    ProfileEmoji.Panda -> "🐼"
    ProfileEmoji.Frog -> "🐸"
    ProfileEmoji.Penguin -> "🐧"
    null -> "👤"
}
