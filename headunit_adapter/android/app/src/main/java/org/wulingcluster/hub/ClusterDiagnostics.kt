package org.wulingcluster.hub

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import org.wulingcluster.theme.WallpaperVideoSample

/** Worker timings share counters, but YUV has no GPU readback or bitmap copy stage. */
internal fun WallpaperVideoSample.timingDetails(forLog: Boolean = false): String {
    val gap = if (forLog) " " else "    "
    fun stage(name: String, ms: Float): String {
        val value = "%.1f".format(Locale.ROOT, ms)
        return if (forLog) "$name=${value}ms" else "$name $value ms"
    }
    return when (path) {
        "NONE" -> ""
        "YUV" -> stage("取像素平面", textureMs) + gap +
            stage(if (forLog) "转换含压暗" else "转位图（含压暗）", copyMs)
        "MIXED" -> stage("纹理/取帧", textureMs) + gap + stage("回读", readbackMs) + gap +
            stage("复制/转换", copyMs)
        else -> stage("纹理", textureMs) + gap + stage(if (forLog) "回读" else "GPU 回读", readbackMs) +
            gap + stage(if (forLog) "复制" else "位图复制", copyMs)
    }
}

/** Only the aggregated wallpaper sample is included. JPEG/sender overwrites are separate. */
internal fun WallpaperVideoSample.diagnosticSuffix(): String {
    val stages = timingDetails(forLog = true)
    return "视频过期=$late 视频限帧=$cadence 视频替换=$replaced 视频取消=$cancelled " +
        "读回路径=$path " + if (stages.isEmpty()) "" else "$stages "
}

/** Only explicitly constructed performance and direction summaries enter this file.
 * Never enqueue a general protocol message, GPS coordinates, road names or frame contents. */
internal class ClusterDiagnostics(private val directory: File) {
    private val worker = ThreadPoolExecutor(
        0, 1, 15L, TimeUnit.SECONDS, ArrayBlockingQueue(64),
        { task -> Thread(task, "ClusterDiagnostics").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardOldestPolicy(),
    )
    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)

    fun restore(consume: (List<String>) -> Unit) {
        worker.execute { runCatching { consume(recent()) } }
    }

    fun record(summary: String) {
        val time = System.currentTimeMillis()
        worker.execute { runCatching { append(stamp.format(Date(time)), summary) } }
    }

    private val log get() = File(directory, "cluster-diagnostics.log")
    private val old get() = File(directory, "cluster-diagnostics.previous")

    internal fun append(time: String, message: String) {
        val line = ("[" + time + "] " + message.take(1024).replace('\n', ' ').replace('\r', ' ') + "\n")
            .toByteArray(Charsets.UTF_8)
        if (log.length() + line.size > MAX_BYTES) {
            if (old.exists() && !old.delete()) return
            if (!log.renameTo(old)) return
        }
        log.appendBytes(line)
    }

    internal fun recent() = listOf(old, log).filter { it.isFile && it.length() <= MAX_BYTES }
        .flatMap { it.readLines() }.takeLast(36)

    internal companion object { const val MAX_BYTES = 128 * 1024 }
}
