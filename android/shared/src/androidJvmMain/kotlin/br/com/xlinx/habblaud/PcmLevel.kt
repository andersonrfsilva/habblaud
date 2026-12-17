package br.com.xlinx.habblaud

import java.nio.ShortBuffer
import kotlin.math.abs

internal fun pcmLevel(samples: ShortBuffer, start: Int, end: Int): Int {
    var sum = 0L
    for (i in start until end) sum += abs(samples[i].toInt())
    return (sum / (end - start)).toInt()
}
