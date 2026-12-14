package com.woorisseum.core.data.security
import com.woorisseum.core.data.local.CardEntity
import com.woorisseum.core.data.local.ExpenseEntity

internal fun LocalFieldCipher.sealCard(row: CardEntity) = row.copy(
    lastFour=seal(row.lastFour,"card:${row.id}:lastFour"), alias=requireNotNull(seal(row.alias,"card:${row.id}:alias")),
    ownerName=seal(row.ownerName,"card:${row.id}:ownerName"))
internal fun LocalFieldCipher.openCard(row: CardEntity) = row.copy(
    lastFour=open(row.lastFour,"card:${row.id}:lastFour"), alias=requireNotNull(open(row.alias,"card:${row.id}:alias")),
    ownerName=open(row.ownerName,"card:${row.id}:ownerName"))
internal fun LocalFieldCipher.sealExpense(row: ExpenseEntity) = row.copy(
    merchant=seal(row.merchant,"expense:${row.id}:merchant"), memo=seal(row.memo,"expense:${row.id}:memo"),
    cardName=seal(row.cardName,"expense:${row.id}:cardName"),spenderName=seal(row.spenderName,"expense:${row.id}:spenderName"),
    cardOwnerSnapshot=seal(row.cardOwnerSnapshot,"expense:${row.id}:cardOwnerSnapshot"))
internal fun LocalFieldCipher.openExpense(row: ExpenseEntity) = row.copy(
    merchant=open(row.merchant,"expense:${row.id}:merchant"), memo=open(row.memo,"expense:${row.id}:memo"),
    cardName=open(row.cardName,"expense:${row.id}:cardName"),spenderName=open(row.spenderName,"expense:${row.id}:spenderName"),
    cardOwnerSnapshot=open(row.cardOwnerSnapshot,"expense:${row.id}:cardOwnerSnapshot"))
