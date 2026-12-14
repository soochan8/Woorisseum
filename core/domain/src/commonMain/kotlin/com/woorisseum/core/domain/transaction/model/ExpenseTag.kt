package com.woorisseum.core.domain.transaction.model

/** 분류와 별도로 사용자가 붙이는 선택 태그다. 고정 지출도 줄일 수 있어 중복 선택을 허용한다. */
enum class ExpenseTag { REDUCIBLE, FIXED_COST, EXCLUDED }
