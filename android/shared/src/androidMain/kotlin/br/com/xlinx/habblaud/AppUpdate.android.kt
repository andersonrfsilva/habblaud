package br.com.xlinx.habblaud

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import br.com.xlinx.habblaud.data.storageContext
import br.com.xlinx.habblaud.resources.Res
import br.com.xlinx.habblaud.resources.update_install
import br.com.xlinx.habblaud.resources.update_install_error
import br.com.xlinx.habblaud.resources.update_ready
import java.io.File

private object AndroidUpdateHost : AppUpdateHost {
    private val preferences get() = storageContext.getSharedPreferences("app_update", Context.MODE_PRIVATE)
    override val app = "zaplaud"
    override val extension = "apk"
    override val directory get() = File(storageContext.cacheDir, "updates")
    override val installedVersion
        get() = storageContext.packageManager.getPackageInfo(storageContext.packageName, 0).versionName.orEmpty()
    override var dismissedVersion: String?
        get() = preferences.getString("dismissed", null)
        set(value) = preferences.edit().putString("dismissed", value).apply()
    override val installsAfterDownload = true
    override val readyText = Res.string.update_ready
    override val installLabel = Res.string.update_install

    override fun check(file: File, release: AppRelease) = checkAppPackage(storageContext, file, release)

    override suspend fun install(file: File, release: AppRelease) {
        val uri = FileProvider.getUriForFile(storageContext, "${storageContext.packageName}.downloads", file)
        try {
            storageContext.startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (e: ActivityNotFoundException) {
            throw AppInstallException(Res.string.update_install_error, e)
        } catch (e: SecurityException) {
            throw AppInstallException(Res.string.update_install_error, e)
        }
    }
}

private val androidAppUpdate = AppUpdate(AndroidUpdateHost)

/** Verificação automática; o build debug não aceita o APK release, que tem outra chave. */
fun checkAppUpdateOnStart() {
    if (storageContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) return
    androidAppUpdate.check(manual = false)
}

val androidAppUpdateUi = appUpdateUi(androidAppUpdate)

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
