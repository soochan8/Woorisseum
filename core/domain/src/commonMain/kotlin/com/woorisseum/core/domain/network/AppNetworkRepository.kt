package com.woorisseum.core.domain.network

import kotlinx.coroutines.flow.StateFlow

/** 기기 연결과 앱 서버까지의 도달 여부다. 화면 문구·플랫폼 네트워크 객체는 노출하지 않는다. */
enum class NetworkStatus { Checking, Connected, Disconnected }
interface AppNetworkRepository {
    val status: StateFlow<NetworkStatus>
    fun setMonitoring(active: Boolean)
    fun requestCheck()
    /** HTTP 전송 실패만 알린다. 인증·권한·업무 오류는 연결 끊김으로 취급하지 않는다. */
    fun reportTransportFailure()
}
