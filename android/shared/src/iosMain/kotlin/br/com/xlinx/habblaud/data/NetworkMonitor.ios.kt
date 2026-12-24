package br.com.xlinx.habblaud.data

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import platform.Network.nw_path_get_status
import platform.Network.nw_path_monitor_cancel
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_status_satisfied
import platform.darwin.DISPATCH_QUEUE_PRIORITY_BACKGROUND
import platform.darwin.dispatch_get_global_queue

@OptIn(ExperimentalForeignApi::class)
internal actual fun networkChanges(): Flow<Unit> = callbackFlow {
    val monitor = nw_path_monitor_create()
    val queue = dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_BACKGROUND.toLong(), 0u)
    nw_path_monitor_set_update_handler(monitor) { path ->
        if (nw_path_get_status(path) == nw_path_status_satisfied) {
            trySend(Unit)
        }
    }
    nw_path_monitor_set_queue(monitor, queue)
    nw_path_monitor_start(monitor)
    awaitClose { nw_path_monitor_cancel(monitor) }
}
