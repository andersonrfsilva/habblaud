package br.com.xlinx.habblaud.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

internal actual fun networkChanges(): Flow<Unit> = emptyFlow()
