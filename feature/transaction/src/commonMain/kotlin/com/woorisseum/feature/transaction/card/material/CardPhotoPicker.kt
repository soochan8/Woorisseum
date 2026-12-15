package com.woorisseum.feature.transaction.card.material

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import com.woorisseum.core.designsystem.media.*
import com.woorisseum.core.domain.transaction.card.material.CardPhotoInput

internal interface CardPhotoSource { suspend fun read(): CardPhotoInput }
internal typealias PhotoReadFailure = com.woorisseum.core.designsystem.media.PhotoReadFailure
internal typealias PhotoReadException = com.woorisseum.core.designsystem.media.PhotoReadException

/** 공통 사진 선택 결과를 카드 자료의 입력 계약으로 변환한다. */
@Composable
internal fun rememberCardPhotoPicker(onPicked: (List<CardPhotoSource>) -> Unit, onFailure: () -> Unit): (Int) -> Unit =
    rememberPhotoPicker(onPicked = { sources -> onPicked(sources.map { source -> object : CardPhotoSource {
        override suspend fun read(): CardPhotoInput = source.read().let { CardPhotoInput(it.bytes, it.name, it.mimeType) }
    } }) }, onFailure = onFailure)

internal fun decodeMaterialImage(bytes: ByteArray, maxDimension: Int): ImageBitmap? = decodePhotoImage(bytes, maxDimension)
