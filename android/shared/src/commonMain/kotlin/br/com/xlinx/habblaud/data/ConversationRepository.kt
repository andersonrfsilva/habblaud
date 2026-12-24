package br.com.xlinx.habblaud.data

import io.ktor.client.HttpClient
import io.ktor.client.plugins.sse.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.client.utils.HttpResponseReceived
import io.ktor.http.*
import io.ktor.util.date.*
import io.ktor.util.AttributeKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.IOException
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal const val FAILURES_BEFORE_NOTICE = 3
private val DEFAULT_TERMINAL_STATUSES = setOf(-1, 401, 403)
private val handshakeResponse = AttributeKey<MutableStateFlow<HttpResponse?>>("habblaud-sse-handshake-response")
private fun defaultStreamJitter(ms: Long): Long =
    (ms + ((ms * 0.25) * (Random.nextDouble() * 2 - 1)).toLong()).coerceAtLeast(0L)
internal fun retryAfterMillis(value: String?): Long = value?.let {
    it.toLongOrNull()?.coerceIn(0, 86400)?.times(1000) ?: runCatching {
        (it.fromHttpToGmtDate().timestamp - getTimeMillis()).coerceIn(0, 86400000)
    }.getOrNull()
} ?: 0L

internal suspend fun awaitRetryOrWakeup(waitMs: Long, wakeup: Flow<Unit>): Boolean {
    if (waitMs <= 0L) return false
    return withTimeoutOrNull(waitMs) {
        if (wakeup.firstOrNull() != null) true else awaitCancellation()
    } ?: false
}

sealed interface StreamEvent {
    data class Data(val type: String, val data: String, val firstConnection: Boolean) : StreamEvent
    data class Failure(val status: Int?, val retryAfter: String? = null) : StreamEvent
    data class Reconnecting(val attempt: Int, val nextRetryMs: Long) : StreamEvent
    data object Connected : StreamEvent
}

/** Ktor joins data fields with CRLF; the established client protocol exposes LF. */
internal fun sseData(data: String): String = data.replace("\r\n", "\n")

class ConversationRepository(private val origin: String, private val client: () -> HttpClient, private val unauthorized: () -> Unit) {
    private var api: HabblaudApi? = null
    constructor(api: HabblaudApi) : this(api.origin, { api.sseClient() }, { api.cancelCalls(); api.cookies.clear() }) { this.api = api }
    private fun once(path: String): Flow<StreamEvent> = flow {
        require(path.startsWith("/api/") && !path.startsWith("//"))
        val streamLabel = streamLabelForPath(path)
        var requestJob: Job? = null
        val transport = client()
        val responseAtHeaders = MutableStateFlow<HttpResponse?>(null)
        // Ktor can lose the response while saving the error body. Capture it before that read.
        val headersSubscription = transport.monitor.subscribe(HttpResponseReceived) { response ->
            if (response.request.attributes.getOrNull(handshakeResponse) === responseAtHeaders) {
                responseAtHeaders.value = response
            }
        }
        try {
            transport.sse(request = {
                // Ktor launches the handshake in client scope, so cancellation must own this request before headers.
                requestJob = executionContext
                attributes.put(handshakeResponse, responseAtHeaders)
                url(origin + path)
                api?.authorize(this)
            }) {
                headersSubscription.dispose()
                responseAtHeaders.value = null
                NetworkDiagnostics.record(streamLabel, "connected")
                emit(StreamEvent.Connected)
                incoming.collect { event -> event.data?.let { emit(StreamEvent.Data(event.event ?: "message", sseData(it), false)) } }
            }
            NetworkDiagnostics.record(streamLabel, "disconnected")
            emit(StreamEvent.Failure(null))
        } catch (cause: CancellationException) { throw cause }
        catch (cause: SSEClientException) {
            val response = cause.response ?: responseAtHeaders.value
            val status = response?.status?.value
            if (status == 401) {
                val owner = api
                if (owner != null) owner.unauthorized(response) else unauthorized()
            }
            var root: Throwable? = cause
            var oversized = false
            while (root != null) { if (root is SseLimitException) oversized = true; root = root.cause }
            val reportedStatus = if (oversized) -1 else status
            NetworkDiagnostics.record(streamLabel, "failure", status = reportedStatus, errorType = cause::class.simpleName)
            emit(StreamEvent.Failure(reportedStatus, response?.headers?.get(HttpHeaders.RetryAfter)))
        } catch (cause: SseLimitException) {
            NetworkDiagnostics.record(streamLabel, "parse_error", status = -1, errorType = cause::class.simpleName)
            emit(StreamEvent.Failure(-1))
        }
        catch (cause: IOException) {
            NetworkDiagnostics.record(streamLabel, "failure", errorType = cause::class.simpleName)
            emit(StreamEvent.Failure(null))
        }
        catch (cause: Exception) {
            NetworkDiagnostics.record(streamLabel, "failure", errorType = cause::class.simpleName)
            emit(StreamEvent.Failure(null))
        }
        finally {
            headersSubscription.dispose()
            requestJob?.cancel()
        }
    }

    fun stream(path: String): Flow<StreamEvent> = stream({ path }, TimeSource.Monotonic)
    fun stream(path: () -> String): Flow<StreamEvent> = stream(path, TimeSource.Monotonic)

    internal fun stream(path: String, timeSource: TimeSource): Flow<StreamEvent> = stream({ path }, timeSource)
    internal fun stream(
        path: () -> String,
        timeSource: TimeSource = TimeSource.Monotonic,
        onDisconnect: () -> Unit = {},
        terminalStatuses: Set<Int> = DEFAULT_TERMINAL_STATUSES,
        terminalOnNotFound: Boolean? = null,
        jitter: (Long) -> Long = ::defaultStreamJitter,
        wakeup: Flow<Unit> = emptyFlow(),
    ): Flow<StreamEvent> = flow {
        var delayMs = 2000L
        var connection = 0
        var failures = 0
        while (true) {
            var connectedAt: TimeMark? = null
            var receivedData = false
            var failure: StreamEvent.Failure? = null
            val currentPath = path()
            val streamLabel = streamLabelForPath(currentPath)
            try {
                once(currentPath).collect { event ->
                    when (event) {
                        is StreamEvent.Connected -> {
                            connectedAt = timeSource.markNow()
                            connection++
                            emit(event)
                        }
                        is StreamEvent.Data -> {
                            receivedData = true
                            emit(event.copy(firstConnection = connection == 1))
                        }
                        is StreamEvent.Failure -> failure = event
                        is StreamEvent.Reconnecting -> Unit
                    }
                }
            } catch (cause: IOException) {
                NetworkDiagnostics.record(streamLabel, "failure", errorType = cause::class.simpleName)
                failure = StreamEvent.Failure(null)
            }
            onDisconnect()
            if (receivedData || connectedAt?.elapsedNow()?.let { it >= 15.seconds } == true) {
                delayMs = 2000L
                failures = 0
            }
            val effectiveTerminal = if (terminalOnNotFound ?: currentPath.contains("/terminal")) terminalStatuses + 404 else terminalStatuses
            val terminal = failure?.status in effectiveTerminal
            val waitMs = maxOf(jitter(delayMs), retryAfterMillis(failure?.retryAfter))
            // Falha de rede passageira (troca de rede, limite de streams): só vira erro depois de 3 seguidas.
            failure?.let {
                failures++
                if (terminal || failures >= FAILURES_BEFORE_NOTICE) emit(it)
                else emit(StreamEvent.Reconnecting(failures, waitMs))
                if (!terminal) NetworkDiagnostics.record(streamLabel, "reconnecting", status = it.status, backoffMs = waitMs)
            }
            if (terminal) return@flow
            val woken = awaitRetryOrWakeup(waitMs, wakeup)
            if (woken) NetworkDiagnostics.record(streamLabel, "wakeup")
            delayMs = if (woken) 2000L else (delayMs * 2).coerceAtMost(30000)
        }
    }
}
