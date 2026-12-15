package com.woorisseum.feature.transaction.capture

/** 지출·장보기 OCR은 공통 이미지 방향 보정과 크기 제한을 사용한다. */
internal fun prepareCaptureImage(bytes: ByteArray): ByteArray? = com.woorisseum.core.designsystem.media.prepareOcrImage(bytes)
