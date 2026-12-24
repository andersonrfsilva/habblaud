package br.com.xlinx.habblaud.data

import io.ktor.client.HttpClient
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.client.utils.HttpRequestIsReadyForSending
import io.ktor.client.utils.HttpResponseReceived
import io.ktor.http.*
import io.ktor.http.content.OutgoingContent
import io.ktor.utils.io.*
import io.ktor.util.AttributeKey
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.IOException
import kotlinx.io.readByteArray
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*
import kotlin.io.encoding.Base64

internal const val MERMAID_SVG_MAX_BYTES = 2 * 1024 * 1024
private const val MERMAID_CACHE_MAX_BYTES = 16 * 1024 * 1024
internal val backgroundDownload = AttributeKey<Unit>("habblaud-background-download")

// Acessado na thread da interface; as instâncias da API não compartilham entradas.
internal class MermaidSvgCache {
    private val entries = mutableMapOf<Pair<HabblaudApi, String>, ByteArray>()
    private var sizeBytes = 0

    operator fun get(key: Pair<HabblaudApi, String>): ByteArray? =
        entries.remove(key)?.also { entries[key] = it }

    operator fun set(key: Pair<HabblaudApi, String>, svg: ByteArray) {
        if (svg.size > MERMAID_CACHE_MAX_BYTES) return
        remove(key)
        while (sizeBytes + svg.size > MERMAID_CACHE_MAX_BYTES) remove(entries.keys.first())
        entries[key] = svg
        sizeBytes += svg.size
    }

    fun remove(key: Pair<HabblaudApi, String>, svg: ByteArray) {
        if (entries[key] === svg) remove(key)
    }

    private fun remove(key: Pair<HabblaudApi, String>) {
        entries.remove(key)?.let { sizeBytes -= it.size }
    }
}

internal suspend fun mermaidResponseBytes(response: HttpResponse): ByteArray? {
    if (!response.status.isSuccess()) return null
    if (response.contentType()?.withoutParameters() != ContentType.Image.SVG) return null
    if ((response.contentLength() ?: 0) > MERMAID_SVG_MAX_BYTES) return null
    val body = response.bodyAsChannel().readBuffer(MERMAID_SVG_MAX_BYTES + 1L)
    return if (body.size > MERMAID_SVG_MAX_BYTES) null else body.readByteArray()
}

/** `detail` = o texto de `error` que o servidor manda no corpo (para mostrar ao usuário), quando houver. */
class ApiException(val status: Int, val retryAfter: String? = null, val code: String? = null, val attachmentsExpired: Boolean = false, val detail: String? = null) : IOException("HTTP $status")
class RedirectException : IOException("Redirecionamento recusado")
internal expect fun httpClient(): HttpClient
internal fun parseJsonObject(body: String): JsonObject = try {
    wireJson.parseToJsonElement(body).jsonObject
} catch (e: SerializationException) {
    NetworkDiagnostics.record("http", "parse_error", errorType = e::class.simpleName)
    throw IOException("Resposta inválida do servidor", e)
} catch (e: IllegalArgumentException) {
    NetworkDiagnostics.record("http", "parse_error", errorType = e::class.simpleName)
    throw IOException("Resposta inválida do servidor", e)
}
internal fun apiError(status: Int, retryAfter: String?, body: String): ApiException {
    val error = runCatching { wireJson.parseToJsonElement(body).jsonObject }.getOrNull()
    return ApiException(status, retryAfter, error?.string("code")?.ifEmpty { null }, error?.flag("attachmentsExpired") == true, error?.string("error")?.take(500)?.ifBlank { null })
}

internal class ApiRequests(private val client: HttpClient) : AutoCloseable {
    private val active = MutableStateFlow(emptyMap<Job, Boolean>())
    private val requestJob = AttributeKey<Job>("habblaud-request-job")

    init {
        client.monitor.subscribe(HttpRequestIsReadyForSending) { request ->
            val job = request.executionContext
            request.attributes.put(requestJob, job)
            active.update { it + (job to request.attributes.contains(backgroundDownload)) }
            job.invokeOnCompletion { active.update { it - job } }
        }
    }

    fun cancelCalls() { cancelCalls(includeDownloads = false) }

    fun cancelCalls(includeDownloads: Boolean, except: HttpResponse? = null) {
        val exceptJob = except?.request?.attributes?.getOrNull(requestJob)
        active.value.forEach { (job, download) ->
            if (job !== exceptJob && (includeDownloads || !download)) job.cancel(CancellationException("Account requests cancelled"))
        }
    }

    override fun close() { cancelCalls(includeDownloads = true); client.close() }
}

class HabblaudApi(val origin: String) : AutoCloseable {
    val attachments = Attachments()
    init { require(UrlPolicy.origin(origin) == origin) }
    val cookies = SessionCookieStore(origin)
    private val base = httpClient()
    private val sseBase = httpClient()
    private val requests = ApiRequests(base)
    private val sseRequests = ApiRequests(sseBase)
    private val cookieGeneration = AttributeKey<Long>("habblaud-cookie-generation")
    init {
        attachCookieListeners(base)
        attachCookieListeners(sseBase)
    }
    private fun attachCookieListeners(client: HttpClient) {
        client.monitor.subscribe(HttpRequestIsReadyForSending) { request ->
            if (!request.attributes.contains(cookieGeneration)) request.attributes.put(cookieGeneration, cookies.generation())
        }
        client.monitor.subscribe(HttpResponseReceived) { response ->
            val generation = response.request.attributes.getOrNull(cookieGeneration) ?: return@subscribe
            cookies.saveFromResponse(response.request.url.toString(), response.headers.getAll(HttpHeaders.SetCookie).orEmpty(), generation)
        }
    }
    fun client(): HttpClient = base
    internal fun sseClient(): HttpClient = sseBase

    internal fun authorize(builder: HttpRequestBuilder) {
        builder.attributes.put(cookieGeneration, cookies.generation())
        cookies.requestHeader(builder.url.buildString())?.let { builder.header(HttpHeaders.Cookie, it) }
    }
    internal fun receive(response: HttpResponse) {
        if (response.status.value in 300..399) {
            NetworkDiagnostics.record("http", "failure", status = response.status.value, errorType = RedirectException::class.simpleName)
            throw RedirectException()
        }
        if (response.status.value == 401) unauthorized(response)
    }
    internal fun unauthorized(response: HttpResponse) {
        val generation = response.request.attributes.getOrNull(cookieGeneration) ?: return
        if (cookies.clear(generation)) {
            requests.cancelCalls(includeDownloads = true, except = response)
            sseRequests.cancelCalls(includeDownloads = true, except = response)
        }
    }
    private suspend fun text(response: HttpResponse): String {
        receive(response)
        val body = response.bodyAsText()
        if (!response.status.isSuccess()) throw apiError(response.status.value, response.headers[HttpHeaders.RetryAfter], body)
        return body
    }

    suspend fun request(path: String, body: JsonObject? = null): String {
        require(path.startsWith("/api/") && !path.startsWith("//"))
        val json = body?.toString()?.encodeToByteArray()
        // O servidor fecha conexões paradas há 5 s e o pool do OkHttp ainda as reaproveita: um GET (idempotente) que
        // falha antes de qualquer resposta tenta uma vez numa conexão nova. POST não repete (poderia duplicar o pedido).
        var received = false
        suspend fun attempt(): String = base.prepareRequest(origin + path) {
            authorize(this)
            if (json != null) {
                method = HttpMethod.Post
                // A stream has no replacement body on Darwin; engine must not replay an ambiguous POST.
                setBody(object : OutgoingContent.WriteChannelContent() {
                    override val contentType = ContentType.Application.Json.withParameter("charset", "utf-8")
                    override val contentLength = json.size.toLong()
                    override suspend fun writeTo(channel: ByteWriteChannel) { channel.writeFully(json) }
                })
            }
        }.execute { received = true; text(it) }
        return try { attempt() } catch (e: IOException) {
            if (e !is RedirectException) {
                NetworkDiagnostics.record("http", "failure", status = (e as? ApiException)?.status, errorType = e::class.simpleName)
            }
            if (body != null || received) throw e
            attempt()
        }
    }

    suspend fun upload(name: String, mime: String, body: AttachmentBody): String = platformUpload(this, name, mime, body)

    internal suspend fun streamedUpload(name: String, mime: String, body: AttachmentBody): String = base.preparePost(origin + "/api/messages/attachments") {
        authorize(this)
        header("X-Habblaud-File-Name", encodeAttachmentName(name))
        header("X-Habblaud-File-Type", mime)
        setBody(object : OutgoingContent.WriteChannelContent() {
            override val contentType = ContentType.Application.OctetStream
            override val contentLength = body.size
            override suspend fun writeTo(channel: ByteWriteChannel) { body.writeTo { bytes, count -> channel.writeFully(bytes, 0, count) } }
        })
    }.execute { text(it) }

    suspend fun login(user: String, password: String) {
        val result = parseJsonObject(request("/api/remote/login", buildJsonObject { put("user", user); put("password", password) }))
        if (!result.flag("ok")) throw IOException("Login recusado")
    }
    suspend fun access(): String = request("/api/access")

    private suspend fun live(action: String, body: JsonObject): JsonObject {
        val response = withTimeoutOrNull(45_000) { request("/api/live/$action", body) }
            ?: run {
                NetworkDiagnostics.record("http", "timeout")
                throw IOException("Tempo esgotado no Live.")
            }
        return parseJsonObject(response)
    }

    suspend fun liveStart() {
        if (live("start", buildJsonObject {})["ready"] != JsonPrimitive(true)) {
            throw IOException("O Live não está pronto.")
        }
    }

    suspend fun liveListen(pcm: ByteArray): String {
        require(pcm.size in 2..640_000 && pcm.size % 2 == 0) { "Gravação inválida." }
        val result = live("listen", buildJsonObject { put("audio", Base64.encode(pcm)) })
        return (result["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw IOException("Transcrição inválida.")
    }

    suspend fun liveSpeak(text: String, voice: String, speed: Float): ByteArray {
        require(text.isNotBlank() && text.length <= 400) { "Texto inválido para leitura." }
        val result = live("speak", buildJsonObject {
            put("text", text)
            put("voice", voice)
            put("speed", speed)
        })
        val audio = (result["audio"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw IOException("Resposta de áudio inválida.")
        if (audio.length !in 4..1_920_000) throw IOException("Tamanho de áudio inválido.")
        val pcm = try {
            Base64.decode(audio)
        } catch (_: IllegalArgumentException) {
            throw IOException("Resposta de áudio inválida.")
        }
        if (pcm.size % 2 != 0) throw IOException("Áudio incompleto.")
        return pcm
    }
    /** Resumo da resposta do agente em até 5 frases (POST /api/summaries; o servidor guarda e reaproveita). */
    suspend fun summary(text: String): String {
        val result = parseJsonObject(request("/api/summaries", buildJsonObject { put("text", text) }))
        return (result["summary"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw IOException("Resposta inválida do servidor")
    }
    suspend fun mermaid(source: String): ByteArray? = try {
        val json = buildJsonObject { put("source", source) }.toString().encodeToByteArray()
        client().preparePost(origin + "/api/mermaid") {
            authorize(this)
            setBody(object : OutgoingContent.WriteChannelContent() {
                override val contentType = ContentType.Application.Json.withParameter("charset", "utf-8")
                override val contentLength = json.size.toLong()
                override suspend fun writeTo(channel: ByteWriteChannel) { channel.writeFully(json) }
            })
        }.execute { response ->
            receive(response)
            mermaidResponseBytes(response)
        }
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        if (e is IOException && e !is RedirectException) {
            NetworkDiagnostics.record("http", "failure", status = (e as? ApiException)?.status, errorType = e::class.simpleName)
        }
        // O bloco volta a código; o motivo fica no log (logcat System.out no Android).
        println("Zaplaud mermaid: pedido falhou (${e::class.simpleName})")
        null
    }
    suspend fun logout(): Boolean = try { request("/api/remote/logout", buildJsonObject {}); true } catch (_: IOException) { false } finally {
        requests.cancelCalls(includeDownloads = true)
        sseRequests.cancelCalls(includeDownloads = true)
        cookies.clear()
    }
    suspend fun avatarBytes(path: String): ByteArray? {
        require(path.startsWith("/api/") && !path.startsWith("//"))
        var received = false
        suspend fun attempt(): ByteArray? = base.prepareGet(origin + path) { authorize(this) }.execute { response ->
            received = true
            receive(response)
            if (!response.status.isSuccess()) return@execute null
            if (response.contentType()?.withoutParameters() != ContentType.Image.PNG) return@execute null
            val channel = response.bodyAsChannel()
            val bytes = ByteArray(1024 * 1024 + 1)
            var count = 0
            while (count < bytes.size) {
                val read = channel.readAvailable(bytes, count, bytes.size - count)
                if (read < 0) break
                count += read
            }
            if (count > 1024 * 1024) null else bytes.copyOf(count)
        }
        return try { attempt() } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            if (e !is RedirectException) {
                NetworkDiagnostics.record("http", "failure", status = (e as? ApiException)?.status, errorType = e::class.simpleName)
            }
            if (received) throw e
            attempt()
        }
    }
    fun cancelCalls() = requests.cancelCalls()
    override fun close() { sseRequests.close(); requests.close() }
}

internal expect suspend fun platformUpload(api: HabblaudApi, name: String, mime: String, body: AttachmentBody): String
