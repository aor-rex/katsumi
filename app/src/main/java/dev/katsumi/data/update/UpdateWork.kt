package dev.katsumi.data.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.katsumi.data.SettingsRepository
import kotlinx.coroutines.flow.first
import java.io.File
import java.util.concurrent.TimeUnit

/** Daily silent update check (24 h, network required); stores an available update for the About card. */
class UpdateCheckWorker(
    ctx: Context,
    params: WorkerParameters,
) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        return try {
            val settings = SettingsRepository(app)
            val version = app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: return Result.success()
            val includePre = settings.includePrereleases.first()
            val info = UpdateChecker().check(version, includePre)
            if (info != null) settings.savePendingUpdate(info) else settings.clearPendingUpdate()
            Result.success()
        } catch (e: Exception) {
            Result.success() // silent on failure
        }
    }
}

object UpdateScheduler {
    const val PERIODIC_WORK = "katsumi-update-check"

    fun schedule(ctx: Context) {
        val request = PeriodicWorkRequestBuilder<UpdateCheckWorker>(24, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(ctx)
            .enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }
}

/** Android side of self-update: FileProvider URI + install intent + unknown-sources permission. */
object UpdateInstaller {
    const val APK_MIME = "application/vnd.android.package-archive"

    fun updatesDir(ctx: Context): File = File(ctx.cacheDir, "updates").apply { mkdirs() }

    fun canInstall(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.packageManager.canRequestPackageInstalls() else true

    fun permissionSettingsIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun installIntent(ctx: Context, apk: File): Intent {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", apk)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, APK_MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /**
     * Verifies the APK is signed with the release certificate, then opens the
     * system installer (or the unknown-sources settings screen when its
     * permission is missing). On any fingerprint mismatch the file is deleted
     * and nothing happens — silent, no installer intent.
     */
    fun install(ctx: Context, apk: File, signer: ApkSigner = PackageManagerApkSigner(ctx)): Boolean {
        if (UpdateSignatureGate.verifyOrDelete(apk, signer) == null) return false
        return try {
            val intent = if (canInstall(ctx)) installIntent(ctx, apk) else permissionSettingsIntent(ctx)
            ctx.startActivity(intent)
            true
        } catch (e: Exception) {
            false
        }
    }
}
