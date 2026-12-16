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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.io.IOException
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal const val FAILURES_BEFORE_NOTICE = 3
private val handshakeResponse = AttributeKey<MutableStateFlow<HttpResponse?>>("habblaud-sse-handshake-response")
internal fun retryAfterMillis(value: String?): Long = value?.let {
    it.toLongOrNull()?.coerceIn(0, 86400)?.times(1000) ?: runCatching {
        (it.fromHttpToGmtDate().timestamp - getTimeMillis()).coerceIn(0, 86400000)
    }.getOrNull()
} ?: 0L

sealed interface StreamEvent {
    data class Data(val type: String, val data: String, val firstConnection: Boolean) : StreamEvent
    data class Failure(val status: Int?, val retryAfter: String? = null) : StreamEvent
    data object Connected : StreamEvent
}

/** Ktor joins data fields with CRLF; the established client protocol exposes LF. */
internal fun sseData(data: String): String = data.replace("\r\n", "\n")

class ConversationRepository(private val origin: String, private val client: () -> HttpClient, private val unauthorized: () -> Unit) {
    private var api: HabblaudApi? = null
    constructor(api: HabblaudApi) : this(api.origin, { api.client() }, { api.cancelCalls(); api.cookies.clear() }) { this.api = api }
    private fun once(path: String): Flow<StreamEvent> = flow {
        require(path.startsWith("/api/") && !path.startsWith("//"))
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
                emit(StreamEvent.Connected)
                incoming.collect { event -> event.data?.let { emit(StreamEvent.Data(event.event ?: "message", sseData(it), false)) } }
            }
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
            emit(StreamEvent.Failure(if (oversized) -1 else status, response?.headers?.get(HttpHeaders.RetryAfter)))
        } catch (_: SseLimitException) { emit(StreamEvent.Failure(-1)) }
        catch (_: IOException) { emit(StreamEvent.Failure(null)) }
        finally {
            headersSubscription.dispose()
            requestJob?.cancel()
        }
    }

    fun stream(path: String): Flow<StreamEvent> = stream({ path }, TimeSource.Monotonic)
    fun stream(path: () -> String): Flow<StreamEvent> = stream(path, TimeSource.Monotonic)

    internal fun stream(path: String, timeSource: TimeSource): Flow<StreamEvent> = stream({ path }, timeSource)
    internal fun stream(
        path: () -> String, timeSource: TimeSource = TimeSource.Monotonic, onDisconnect: () -> Unit = {},
    ): Flow<StreamEvent> = flow {
        var delayMs = 2000L
        var connection = 0
        var failures = 0
        while (true) {
            var connectedAt: TimeMark? = null
            var failure: StreamEvent.Failure? = null
            try {
                once(path()).collect { event ->
                    when (event) {
                        is StreamEvent.Connected -> {
                            connectedAt = timeSource.markNow()
                            connection++
                            emit(event)
                        }
                        is StreamEvent.Data -> emit(event.copy(firstConnection = connection == 1))
                        is StreamEvent.Failure -> failure = event
                    }
                }
            } catch (_: IOException) { failure = StreamEvent.Failure(null) }
            onDisconnect()
            if (connectedAt?.elapsedNow()?.let { it >= 15.seconds } == true) {
                delayMs = 2000L
                failures = 0
            }
            val terminal = failure?.status in listOf(-1, 401, 403, 404) || failure?.status?.let { it in 300..399 } == true
            // Falha de rede passageira (troca de rede, limite de streams): só avisa depois de 3 seguidas.
            failure?.let { failures++; if (terminal || failures >= FAILURES_BEFORE_NOTICE) emit(it) }
            if (terminal) return@flow
            delay(maxOf(delayMs, retryAfterMillis(failure?.retryAfter)))
            delayMs = (delayMs * 2).coerceAtMost(30000)
        }
    }
}
