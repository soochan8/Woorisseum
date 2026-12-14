package com.woorisseum.feature.transaction.capture

/** 방향을 보정하고 긴 변 2,400px 이하의 JPEG로 변환한다. 원본 갤러리 파일은 변경하지 않는다. */
internal expect fun prepareCaptureImage(bytes: ByteArray): ByteArray?
