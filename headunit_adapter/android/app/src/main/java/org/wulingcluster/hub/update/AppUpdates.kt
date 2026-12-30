package org.wulingcluster.hub.update

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.wulingcluster.hub.ClusterHubRuntime as Hub
import org.wulingcluster.protocol.ClusterLinkSnapshot
import org.wulingcluster.sdk.StandardVehicleState

internal enum class UpdateStage { IDLE, CHECKING, DOWNLOADING, VERIFYING, READY, ERROR }

internal data class UpdateState(
    val installedVersion: String = "",
    val installedCode: Long = 0,
    val automatic: Boolean = true,
    val source: UpdateSource = UpdateSource.AUTO,
    val release: AppRelease? = null,
    val stage: UpdateStage = UpdateStage.IDLE,
    val message: String = "",
    val received: Long = 0,
    val bytesPerSecond: Long = 0,
    val activeSource: UpdateSource? = null,
    val parked: Boolean = false,
    val canInstall: Boolean = false,
    val dialog: Boolean = false,
    val automaticPrompt: Boolean = false,
) {
    val hasUpdate get() = (release?.versionCode ?: 0) > installedCode
    val busy get() = stage == UpdateStage.CHECKING || stage == UpdateStage.DOWNLOADING ||
        stage == UpdateStage.VERIFYING
}

internal fun updateParked(link: ClusterLinkSnapshot, car: StandardVehicleState) =
    link.vehicleFresh && car.vehicleFresh == true && link.deviceInfo.modelId == car.modelId &&
        car.gearValid && car.gear == "P" && car.speedKmh == 0

internal fun shouldPrompt(code: Long, installed: Long, skipped: Long, manual: Boolean) =
    code > installed && (manual || code != skipped)

internal const val UPDATE_DAY = 24 * 60 * 60 * 1000L
internal fun nextCheckDelay(now: Long, success: Long, failed: Long): Long {
    // Some car clocks jump when the network comes back after boot.
    val interval = if (failed > success) 15 * 60_000L else UPDATE_DAY
    val age = now - maxOf(success, failed)
    return if (age in 0 until interval) interval - age else 0L
}

/** UI actions run on the main thread. The service, renderer and vehicle receiver never wait for the network. */
internal object AppUpdates {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val client = UpdateClient()
    private lateinit var app: Context
    private lateinit var prefs: SharedPreferences
    private val current = MutableStateFlow(UpdateState())
    val state = current.asStateFlow()
    private var task: Job? = null
    private var foreground = false

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        prefs = app.getSharedPreferences("app_updates", Context.MODE_PRIVATE)
        val info = app.packageManager.getPackageInfo(app.packageName, 0)
        val source = UpdateSource.entries.find { it.name == prefs.getString("source", null) }
        val release = ReleaseCatalog.restore(prefs.getString("release", null))
        val automatic = prefs.getBoolean("auto", true)
        val pending = release != null && automatic && prefs.getBoolean("pending", false) &&
            shouldPrompt(release.versionCode, info.longVersionCode, prefs.getLong("skip", 0), false)
        val restoreDownload = release != null && release.versionCode > info.longVersionCode &&
            prefs.getString("downloaded", null) == release.sha256
        current.value = UpdateState(
            installedVersion = info.versionName.orEmpty().removePrefix("v"),
            installedCode = info.longVersionCode,
            automatic = automatic,
            source = source ?: UpdateSource.AUTO,
            release = release, dialog = pending, automaticPrompt = pending,
            stage = if (restoreDownload) UpdateStage.VERIFYING else UpdateStage.IDLE,
        )
        // Authorization settings can cause the system to reclaim the app process.
        if (restoreDownload && release != null) scope.launch {
            try {
                verify(File(directory, release.fileName), release)
                current.update { it.copy(stage = UpdateStage.READY, canInstall = permission()) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                prefs.edit().remove("downloaded").apply()
                current.update { it.copy(stage = UpdateStage.IDLE) }
            }
        }
    }

    private fun parked() = foreground && updateParked(Hub.link.value, Hub.vehicle.value)
    private fun permission() = runCatching { ApkInstaller.canInstall(app) }.getOrDefault(false)

    /** Bound to the resumed hub, never opens windows from the boot service. */
    suspend fun whileResumed() = coroutineScope {
        foreground = true
        current.update { it.copy(parked = parked(), canInstall = permission()) }
        try {
            launch {
                combine(Hub.link, Hub.vehicle, ::updateParked)
                    .distinctUntilChanged().flowOn(Dispatchers.Default)
                    .collect { safe -> current.update { it.copy(parked = safe) } }
            }
            delay(4000)
            while (isActive) {
                val wait = delayUntilCheck()
                val s = current.value
                if (wait > 0) {
                    delay(wait)
                } else if (s.automatic && !s.busy && !s.dialog && s.stage != UpdateStage.READY) {
                    checkLatest(manual = false)
                    task?.join()
                } else delay(60_000)
            }
        } finally {
            foreground = false
            current.update { it.copy(parked = false) }
        }
    }

    private fun delayUntilCheck() = nextCheckDelay(
        System.currentTimeMillis(), prefs.getLong("lastCheck", 0), prefs.getLong("failedCheck", 0),
    )

    fun setAutomatic(enabled: Boolean) {
        prefs.edit().putBoolean("auto", enabled).apply {
            if (!enabled) remove("pending")
        }.apply()
        current.update { it.copy(automatic = enabled, dialog = it.dialog && (enabled || !it.automaticPrompt)) }
        if (enabled && !current.value.busy && current.value.stage != UpdateStage.READY && delayUntilCheck() == 0L) {
            checkLatest(manual = false)
        }
    }

    fun setSource(source: UpdateSource) {
        if (current.value.busy || current.value.source == source) return
        prefs.edit().putString("source", source.name).remove("lastCheck").remove("failedCheck")
            .remove("release").remove("pending").apply()
        current.update {
            it.copy(source = source, release = null, dialog = false, stage = UpdateStage.IDLE,
                message = "", activeSource = null)
        }
    }

    fun check() = checkLatest(manual = true)

    private fun checkLatest(manual: Boolean) {
        val before = current.value
        if (before.busy) return
        current.update { it.copy(stage = UpdateStage.CHECKING, message = "", dialog = false) }
        task = scope.launch {
            try {
                val release = client.latest(before.source, before.installedCode)
                val skipped = prefs.getLong("skip", 0)
                val notify = (manual || current.value.automatic) &&
                    shouldPrompt(release.versionCode, before.installedCode, skipped, manual)
                val text = when {
                    release.versionCode < before.installedCode -> "当前版本高于已发布版本"
                    release.versionCode == before.installedCode -> "已是最新版本"
                    !manual && skipped == release.versionCode -> "已跳过此版本，可手动查看"
                    else -> "发现新版 ${release.tag}"
                }
                val ready = before.stage == UpdateStage.READY && before.release?.sha256 == release.sha256
                prefs.edit().putLong("lastCheck", System.currentTimeMillis()).remove("failedCheck")
                    .putString("release", release.cached()).putBoolean("pending", notify).apply()
                current.update {
                    it.copy(release = release, stage = if (ready) UpdateStage.READY else UpdateStage.IDLE,
                        message = if (ready) "" else "$text · ${release.source.label}", dialog = notify,
                        automaticPrompt = !manual)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                prefs.edit().putLong("failedCheck", System.currentTimeMillis()).apply()
                current.update {
                    it.copy(stage = if (before.stage == UpdateStage.READY) UpdateStage.READY else UpdateStage.ERROR,
                        message = "暂时无法检查更新，请检查网络或切换线路后重试")
                }
            }
        }
    }

    fun showNotes() {
        if (parked() && current.value.release != null) {
            current.update { it.copy(dialog = true, automaticPrompt = false) }
        }
    }

    fun dismiss() {
        prefs.edit().remove("pending").apply()
        current.update { it.copy(dialog = false) }
    }

    fun skip() {
        val code = current.value.release?.versionCode ?: return
        prefs.edit().putLong("skip", code).remove("pending").apply()
        current.update { it.copy(dialog = false, message = "已跳过此版本，可手动查看") }
    }

    private val directory get() = File(app.cacheDir, "app-updates")

    fun download() {
        val before = current.value
        val release = before.release ?: return
        if (!before.hasUpdate || before.busy || !parked()) return
        current.update {
            it.copy(stage = UpdateStage.DOWNLOADING, message = "", received = 0, bytesPerSecond = 0,
                activeSource = null)
        }
        task = scope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    val dir = directory
                    check(dir.isDirectory || dir.mkdirs()) { "无法创建更新目录" }
                    dir.listFiles()?.filter { it.isFile && it.name.startsWith("WulingClusterHub-") &&
                        it.extension == "apk" }?.forEach { it.delete() }
                    check(dir.usableSpace > release.size) { "车机存储空间不足，请清理后重试" }
                    File(dir, release.fileName)
                }
                var previous = 0L
                var start = 0L
                client.download(before.source, release, file) { source, received ->
                    val now = SystemClock.elapsedRealtime()
                    if (received == 0L || received == release.size || now - start >= 350) {
                        val speed = if (received == 0L) 0L else
                            (received - previous) * 1000 / (now - start).coerceAtLeast(1L)
                        current.update { it.copy(activeSource = source, received = received, bytesPerSecond = speed) }
                        start = now
                        previous = received
                    }
                }
                current.update { it.copy(stage = UpdateStage.VERIFYING) }
                verify(file, release)
                prefs.edit().putString("downloaded", release.sha256).apply()
                current.update { it.copy(stage = UpdateStage.READY, canInstall = permission(), message = "") }
            } catch (e: CancellationException) {
                current.update { it.copy(stage = UpdateStage.IDLE, message = "下载已取消") }
                throw e
            } catch (e: Exception) {
                failure(e)
            }
        }
    }

    fun cancel() {
        if (current.value.stage == UpdateStage.DOWNLOADING) task?.cancel()
    }

    private suspend fun verify(file: File, release: AppRelease) = withContext(Dispatchers.IO) {
        try {
            ApkInstaller.verify(app, file, release.versionCode, release.sha256)
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }

    private fun failure(e: Exception) {
        val message = if (e is IllegalStateException || e is IOException) e.message else null
        current.update { it.copy(stage = UpdateStage.ERROR, message = message ?: "无法完成更新，请重试") }
    }

    fun install(context: Context) {
        val before = current.value
        val release = before.release ?: return
        if (before.stage != UpdateStage.READY || !before.hasUpdate || !parked()) return
        task = scope.launch {
            val file = File(directory, release.fileName)
            current.update { it.copy(stage = UpdateStage.VERIFYING, message = "") }
            try {
                verify(file, release)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure(e)
                return@launch
            }
            current.update { it.copy(stage = UpdateStage.READY, canInstall = permission()) }
            if (!parked() || !current.value.dialog) return@launch
            try {
                if (current.value.canInstall) ApkInstaller.install(context, file)
                else ApkInstaller.requestPermission(context)
            } catch (e: IllegalStateException) {
                current.update { it.copy(message = e.message ?: "无法打开系统安装程序") }
            }
        }
    }
}
