package org.wulingcluster.hub.update

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.security.MessageDigest

class UpdateApkProvider : FileProvider()

internal object ApkInstaller {
    internal data class Identity(val packageName: String, val versionCode: Long, val signers: Set<String>)

    // Compare all current signers. A certificate in the signing history alone is insufficient.
    private fun PackageInfo.identity() = Identity(
        packageName,
        longVersionCode,
        signingInfo?.apkContentsSigners.orEmpty().map { it.toCharsString() }.toSet(),
    )

    internal fun checkIdentity(installed: Identity, archive: Identity, expectedVersionCode: Long) {
        check(archive.packageName == installed.packageName) { "安装包与当前应用包名不符" }
        check(archive.versionCode == expectedVersionCode && archive.versionCode > installed.versionCode) {
            "安装包版本不符或无需升级，请重新检查更新"
        }
        check(installed.signers.isNotEmpty() && installed.signers.none { it.isBlank() } &&
            archive.signers == installed.signers) {
            "安装包与当前应用签名不一致，无法覆盖安装"
        }
    }

    internal fun checkDigest(file: File, expectedSha256: String) {
        val actual = platform("无法读取安装包，请重新下载") {
            val hash = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    hash.update(buffer, 0, count)
                }
            }
            hash.digest().joinToString("") { "%02x".format(it) }
        }
        check(actual.equals(expectedSha256, ignoreCase = true)) { "安装包 SHA-256 校验失败，请重新下载" }
    }

    private fun checkFile(context: Context, file: File) {
        val valid = platform("无法访问安装包，请重新下载") {
            file.isFile && file.extension == "apk" &&
                file.canonicalFile.parentFile == File(context.cacheDir.canonicalFile, "app-updates")
        }
        check(valid) { "安装包不存在或路径无效，请重新下载" }
    }

    /** Run on an IO dispatcher after downloading and again before requesting installation. */
    @Suppress("DEPRECATION")
    fun verify(context: Context, file: File, expectedVersionCode: Long, expectedSha256: String) {
        checkFile(context, file)
        checkDigest(file, expectedSha256)
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val current = platform("无法读取当前应用的签名") {
            pm.getPackageInfo(context.packageName, flags).identity()
        }
        val archive = platform("安装包损坏或系统无法验证其签名") {
            checkNotNull(pm.getPackageArchiveInfo(file.absolutePath, flags)).identity()
        }
        checkIdentity(current, archive, expectedVersionCode)
    }

    fun canInstall(context: Context): Boolean = platform("无法读取车机的安装权限") {
        context.packageManager.canRequestPackageInstalls()
    }

    fun requestPermission(context: Context) {
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", context.packageName, null))
        platform("车机未提供授权页面，请在系统设置中允许本应用安装未知应用") {
            context.launch(intent)
        }
    }

    fun install(context: Context, file: File) {
        check(canInstall(context)) { "请先在车机设置中允许本应用安装未知应用" }
        checkFile(context, file)
        platform("无法打开系统安装程序，请检查车机是否允许安装应用") {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.appupdates", file)
            context.launch(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                clipData = ClipData.newRawUri("APK", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        }
    }

    private fun Context.launch(intent: Intent) {
        if (this !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
    }

    private inline fun <T> platform(message: String, action: () -> T): T =
        try {
            action()
        } catch (e: Exception) {
            throw IllegalStateException(message, e)
        }
}
