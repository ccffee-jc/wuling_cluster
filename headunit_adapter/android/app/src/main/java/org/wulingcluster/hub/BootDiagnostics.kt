package org.wulingcluster.hub

import android.content.Context
import android.util.Log
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 只保存本应用的启动阶段和结果，锁屏期间也能读写。不记录车况、地址或白名单内容。 */
internal object BootDiagnostics {
    const val LIMIT = 20
    private val worker = ThreadPoolExecutor(
        0, 1, 15L, TimeUnit.SECONDS, ArrayBlockingQueue(48),
        { task -> Thread(task, "BootDiagnostics").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardOldestPolicy(),
    )
    private val entries = MutableStateFlow<List<String>?>(null)
    val history = entries.asStateFlow()

    fun record(context: Context, message: String) = enqueue(context, message)
    fun load(context: Context) = enqueue(context, null)

    private fun enqueue(context: Context, message: String?) {
        val app = context.applicationContext
        val at = System.currentTimeMillis()
        worker.execute {
            try {
                val prefs = app.createDeviceProtectedStorageContext()
                    .getSharedPreferences("cluster_boot_history", Context.MODE_PRIVATE)
                val previous = prefs.getString("recent", null).orEmpty()
                    .lineSequence().filter { it.isNotBlank() }.take(LIMIT).toList()
                if (message == null) {
                    entries.value = previous
                } else {
                    val time = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss", Locale.ROOT)
                        .format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))
                    val next = prepend(previous, time, message)
                    entries.value = next
                    if (!prefs.edit().putString("recent", next.joinToString("\n")).commit()) {
                        Log.w("ClusterBoot", "启动记录未写入存储")
                    }
                }
            } catch (e: RuntimeException) {
                Log.w("ClusterBoot", "无法访问启动记录", e)
                if (entries.value == null) entries.value = listOf("无法读取本地启动记录")
            }
        }
    }

    internal fun prepend(previous: List<String>, time: String, message: String): List<String> {
        val line = message.take(160).replace('\n', ' ').replace('\r', ' ')
        return listOf("$time   $line") + previous.take(LIMIT - 1)
    }

    /** 仅在诊断窗口打开或手动刷新时读取。系统可能限制普通应用读取此属性。 */
    fun readIpo(packageName: String): IpoMembership {
        val value = runCatching {
            val process = ProcessBuilder("/system/bin/getprop", "persist.ipo.shutdown.process.wl").start()
            try {
                if (process.waitFor(2, TimeUnit.SECONDS) && process.exitValue() == 0)
                    process.inputStream.bufferedReader().use { it.readLine() }
                else null
            } finally {
                process.destroy()
            }
        }.getOrNull()
        return IpoMembership.resolve(value, packageName)
    }
}

internal enum class IpoMembership(val label: String) {
    UNKNOWN("未配置或不可读，无法确认"),
    INCLUDED("已列入扩展名单"),
    REMOVED("被标记为移出名单"),
    ABSENT("扩展名单中未找到本应用"),
    CONFLICT("包含冲突条目，无法确认");

    companion object {
        fun resolve(value: String?, packageName: String): IpoMembership {
            val items = value.orEmpty().split('/').map { it.trim() }.filter { it.isNotEmpty() }
            val included = packageName in items
            val removed = "!$packageName" in items
            return when {
                items.isEmpty() -> UNKNOWN
                included && removed -> CONFLICT
                removed -> REMOVED
                included -> INCLUDED
                else -> ABSENT
            }
        }
    }
}
