package br.com.xlinx.habblaud.data

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.sse.SSE
import java.util.concurrent.TimeUnit

internal actual fun httpClient(): HttpClient = HttpClient(OkHttp) {
    followRedirects = false
    expectSuccess = false
    engine {
        config {
            dispatcher(okhttp3.Dispatcher().apply {
                maxRequests = 64
                maxRequestsPerHost = 16
            })
            followRedirects(false)
            followSslRedirects(false)
            // Permite failover IPv6->IPv4 em redes dual-stack; o interceptor isOneShot impede replay de POST.
            retryOnConnectionFailure(true)
            // Mantém 3 s para compatibilidade com servidores antigos (Keep-Alive: timeout=5); HTTP/2 usa pingInterval.
            connectionPool(okhttp3.ConnectionPool(8, 3, TimeUnit.SECONDS))
            connectTimeout(20, TimeUnit.SECONDS)
            writeTimeout(25, TimeUnit.SECONDS)
            readTimeout(45, TimeUnit.SECONDS)
            pingInterval(15, TimeUnit.SECONDS)
            authenticator(okhttp3.Authenticator.NONE)
            proxyAuthenticator(okhttp3.Authenticator.NONE)
            addInterceptor { chain ->
                val request = chain.request()
                val body = request.body
                if (body == null) chain.proceed(request) else {
                    val oneShot = object : okhttp3.RequestBody() {
                        override fun contentType() = body.contentType()
                        override fun contentLength() = body.contentLength()
                        override fun isDuplex() = body.isDuplex()
                        override fun isOneShot() = true
                        override fun writeTo(sink: okio.BufferedSink) = body.writeTo(sink)
                    }
                    chain.proceed(request.newBuilder().method(request.method, oneShot).build())
                }
            }
            cookieJar(okhttp3.CookieJar.NO_COOKIES)
        }
    }
    install(SSE) { maxReconnectionAttempts = 0 }
}.also { it.installBoundedSse() }

internal actual suspend fun platformUpload(api: HabblaudApi, name: String, mime: String, body: AttachmentBody): String = api.streamedUpload(name, mime, body)
