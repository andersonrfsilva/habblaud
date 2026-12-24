package br.com.xlinx.habblaud.data

import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce

internal const val NETWORK_CHANGE_DEBOUNCE_MS = 750L

internal expect fun networkChanges(): Flow<Unit>

@OptIn(FlowPreview::class)
internal fun debouncedNetworkChanges(
    source: Flow<Unit> = networkChanges(),
    debounceMs: Long = NETWORK_CHANGE_DEBOUNCE_MS,
): Flow<Unit> = source.debounce(debounceMs)
