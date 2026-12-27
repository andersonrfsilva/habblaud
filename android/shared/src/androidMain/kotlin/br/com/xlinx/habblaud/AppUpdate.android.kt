package br.com.xlinx.habblaud

import android.content.Context
import androidx.core.content.pm.PackageInfoCompat
import br.com.xlinx.habblaud.data.ApiException
import br.com.xlinx.habblaud.data.apiError
import br.com.xlinx.habblaud.data.parseJsonObject
import br.com.xlinx.habblaud.data.streamFileDownload
import br.com.xlinx.habblaud.data.string
import io.ktor.client.HttpClient
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.contentLength
import io.ktor.http.isSuccess
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.io.readByteArray
import java.io.File
import java.io.IOException
import java.security.MessageDigest

internal const val UPDATER_ORIGIN = "https://updater.xlinx.com.br"
private const val CHECK_MAX_BYTES = 64 * 1024L
private const val RELEASE_MAX_BYTES = 200 * 1024 * 1024L
private val VERSION = Regex("[0-9]{1,9}(\\.[0-9]{1,9}){1,3}")
private val SHA256 = Regex("[0-9a-f]{64}")

internal data class AppRelease(val version: String, val sha256: String, val size: Long)

/** O arquivo baixado não é a versão anunciada. */
internal class AppReleaseMismatch : IOException("A atualização baixada não confere")

internal fun isNewerVersion(candidate: String, installed: String): Boolean {
    if (!VERSION.matches(candidate) || !VERSION.matches(installed)) return false
    val new = candidate.split('.').map(String::toInt)
    val old = installed.split('.').map(String::toInt)
    for (i in 0 until maxOf(new.size, old.size)) {
        val difference = (new.getOrNull(i) ?: 0).compareTo(old.getOrNull(i) ?: 0)
        if (difference != 0) return difference > 0
    }
    return false
}

internal fun parseAppRelease(body: String, installed: String): AppRelease? {
    val json = parseJsonObject(body)
    val version = json.string("latest").orEmpty()
    if (!isNewerVersion(version, installed)) return null
    val sha256 = json.string("sha256").orEmpty().lowercase()
    val size = json.string("size")?.toLongOrNull() ?: 0
    if (!SHA256.matches(sha256) || size !in 1..RELEASE_MAX_BYTES) throw IOException("Resposta inválida do Updater")
    return AppRelease(version, sha256, size)
}

internal suspend fun HttpClient.checkAppRelease(installed: String, origin: String = UPDATER_ORIGIN): AppRelease? =
    prepareGet("$origin/api/check") {
        parameter("app", "zaplaud")
        parameter("versao", installed)
    }.execute { response ->
        val status = response.status.value
        if (status == 404) return@execute null
        val retryAfter = response.headers[HttpHeaders.RetryAfter]
        val body = if ((response.contentLength() ?: 0) > CHECK_MAX_BYTES) null
            else response.bodyAsChannel().readBuffer(CHECK_MAX_BYTES + 1).takeIf { it.size <= CHECK_MAX_BYTES }?.readByteArray()?.decodeToString()
        if (!response.status.isSuccess()) throw if (body == null) ApiException(status, retryAfter) else apiError(status, retryAfter, body)
        parseAppRelease(body ?: throw IOException("Resposta grande demais"), installed)
    }

internal suspend fun HttpClient.downloadAppRelease(
    release: AppRelease, directory: File, origin: String = UPDATER_ORIGIN, progress: (Long) -> Unit = {},
): File = withContext(Dispatchers.IO) {
    val target = File(directory, "zaplaud-${release.version}.apk")
    if (target.length() == release.size && sha256(target) == release.sha256) return@withContext target
    directory.deleteRecursively()
    if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Não foi possível criar a pasta da atualização")
    val part = File(directory, "${target.name}.part")
    try {
        val digest = MessageDigest.getInstance("SHA-256")
        var received = 0L
        part.outputStream().use { output ->
            prepareGet("$origin/api/download/zaplaud/${release.version}").execute { response ->
                streamFileDownload(response, write = { bytes, count ->
                    received += count
                    if (received > release.size) throw AppReleaseMismatch()
                    digest.update(bytes, 0, count)
                    output.write(bytes, 0, count)
                }, progress = { done, _ -> progress(done) })
            }
        }
        if (received != release.size || digest.hex() != release.sha256) throw AppReleaseMismatch()
        ensureActive()
        if (!part.renameTo(target)) throw IOException("Não foi possível guardar a atualização")
        target
    } finally {
        part.delete()
    }
}

// A assinatura quem garante é o Android: o instalador recusa um APK com chave diferente da instalada.
internal fun checkAppPackage(context: Context, file: File, release: AppRelease) {
    val packages = context.packageManager
    val installed = packages.getPackageInfo(context.packageName, 0)
    val candidate = packages.getPackageArchiveInfo(file.path, 0)
    if (candidate == null || candidate.packageName != context.packageName || candidate.versionName != release.version ||
        PackageInfoCompat.getLongVersionCode(candidate) <= PackageInfoCompat.getLongVersionCode(installed)
    ) {
        file.delete()
        throw AppReleaseMismatch()
    }
}

private fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.forEachBlock { bytes, count -> digest.update(bytes, 0, count) }
    return digest.hex()
}

private fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it) }
