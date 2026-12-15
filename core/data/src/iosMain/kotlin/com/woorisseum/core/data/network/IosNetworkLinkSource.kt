package com.woorisseum.core.data.network

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import platform.Network.*
import platform.darwin.*

/** NWPath의 연결은 실제 인터넷 도달과 다를 수 있어 공통 계층의 읽기 probe로 보완한다. */
@OptIn(ExperimentalForeignApi::class)
internal class IosNetworkLinkSource : NetworkLinkSource {
    override fun observe() = callbackFlow {
        val monitor = nw_path_monitor_create()
        nw_path_monitor_set_update_handler(monitor) { path ->
            trySend(nw_path_get_status(path) == nw_path_status_satisfied)
        }
        nw_path_monitor_set_queue(monitor, dispatch_get_main_queue())
        nw_path_monitor_start(monitor)
        awaitClose { nw_path_monitor_cancel(monitor) }
    }.conflate()
}
