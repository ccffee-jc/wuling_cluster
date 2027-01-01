package org.wulingcluster.hub

import java.net.InetAddress
import java.net.NetworkInterface
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.Paths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.wulingcluster.protocol.ClusterLinkSnapshot

internal data class InstrumentUsbStatus(
    val summary: String,
    val detail: String = "",
    val interfaceName: String? = null,
    val mbps: Double? = null,
) {
    val slow get() = mbps == 12.0 || mbps == 1.5

    companion object {
        val disconnected = InstrumentUsbStatus("等待仪表连接")
        val checking = InstrumentUsbStatus("正在检测")
    }
}

// Include the socket identity so a new connection on the same interface triggers a new check.
internal data class InstrumentConnection(val local: InetAddress?, val port: Int, val peer: String)

internal fun ClusterLinkSnapshot.instrumentConnection(): InstrumentConnection? = when {
    port10010Connected -> InstrumentConnection(local10010, 10010, remote10010)
    port10011Connected -> InstrumentConnection(local10011, 10011, remote10011)
    else -> null
}

/** Only follow the instrument socket's NIC to its own USB device. Never scan sibling devices. */
internal class InstrumentUsbProbe(
    private val interfaceFor: (InetAddress) -> String? = { address ->
        NetworkInterface.getNetworkInterfaces()?.asSequence()?.singleOrNull { nic ->
            nic.inetAddresses.asSequence().any { it == address }
        }?.name
    },
    private val deviceFor: (String) -> String = { nic ->
        Paths.get("/sys/class/net", nic, "device").toRealPath().toString()
    },
    private val speedFor: (String) -> String? = { device ->
        Files.newBufferedReader(Paths.get(device, "speed")).use { it.readLine() }
    },
) {
    fun read(address: InetAddress?): InstrumentUsbStatus {
        var nic: String? = null
        fun unknown(reason: String) = InstrumentUsbStatus("无法读取", reason, nic)
        try {
            if (address == null || address.isAnyLocalAddress) return unknown("仪表连接缺少本地地址")
            if (address.isLoopbackAddress) return InstrumentUsbStatus("非 USB", "当前使用本机回环连接")
            val name = interfaceFor(address)?.takeIf { NIC.matches(it) && it != "." && it != ".." }
                ?: return unknown("未能唯一匹配仪表网络接口")
            nic = name
            val path = deviceFor(name)
            val node = path.substringAfterLast('/')
            val match = USB_NODE.matchEntire(node)
                ?: return InstrumentUsbStatus("非 USB · $name", "此接口未直接连接 USB 设备", name)
            val device = if (':' in node) {
                // e.g. .../1-1/1-1.4/1-1.4:1.0 → 1-1.4 only. 1-1 may be a faster hub.
                path.substringBeforeLast('/').takeIf { it.substringAfterLast('/') == match.groupValues[1] }
                    ?: return unknown("无法确认 $name 对应的 USB 设备")
            } else path
            val speed = speedFor(device)?.trim()?.toDoubleOrNull()?.takeIf { it in USB_SPEEDS }
                ?: return unknown("$name 的 USB 速率读数无效")
            val rate = speed.toString().removeSuffix(".0") + " Mbps"
            val detail = if (speed < 480.0) {
                "仪表 USB 仅 $rate，投屏可能卡顿。请停车后检查连接。"
            } else {
                "这是 USB 协商速率。实际投屏帧率请看仪表解码。"
            }
            return InstrumentUsbStatus("$rate · $name", detail, name, speed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // NetworkInterface can also throw runtime exceptions on customized Android builds.
            val source = nic?.let { "$it 的 USB" } ?: "仪表 USB"
            return if (e is AccessDeniedException || e is SecurityException) {
                unknown("系统限制读取 ${source} 协商速率")
            } else {
                unknown("${source} 信息暂不可用，将自动重试")
            }
        }
    }

    private companion object {
        val NIC = Regex("[A-Za-z0-9_.-]{1,15}")
        val USB_NODE = Regex("""([1-9]\d*-[1-9]\d*(?:\.[1-9]\d*)*)(?::\d+\.\d+)?""")
        val USB_SPEEDS = setOf(1.5, 12.0, 480.0, 5000.0, 10000.0, 20000.0, 40000.0, 80000.0, 120000.0)
    }
}

/** Read only on connection changes and a slow timer. Publish on the service's main dispatcher. */
internal class InstrumentUsbMonitor(
    private val clockMs: () -> Long,
    private val read: (InetAddress?) -> InstrumentUsbStatus = InstrumentUsbProbe()::read,
    private val waitMs: suspend (Long) -> Unit = { delay(it) },
) {
    private var lastReminder: Long? = null

    suspend fun watch(
        connection: StateFlow<InstrumentConnection?>,
        publish: (InstrumentUsbStatus) -> Unit,
        remind: (String) -> Unit,
    ) {
        connection.collectLatest { target ->
            if (target == null) {
                publish(InstrumentUsbStatus.disconnected)
                return@collectLatest
            }
            publish(InstrumentUsbStatus.checking)
            var previous: InstrumentUsbStatus? = null
            var warned = false
            while (currentCoroutineContext().isActive) {
                val sample = withContext(Dispatchers.IO) { read(target.local) }
                if (target != connection.value) {
                    // StateFlow may conflate A → B → A. Drop stale I/O without permanently
                    // ending the poller if collectLatest never observes the brief switch.
                    previous = null
                    waitMs(100L)
                    continue
                }
                if (sample.slow && previous != sample) {
                    // Recheck before showing any warning during enumeration or a port switch.
                    publish(InstrumentUsbStatus.checking)
                    previous = sample
                    waitMs(1_500L)
                    continue
                }
                publish(sample)
                previous = sample
                if (sample.slow && !warned) {
                    val now = clockMs()
                    val last = lastReminder
                    if (last == null || now - last >= 180_000L) {
                        lastReminder = now
                        remind(sample.detail)
                    }
                    warned = true
                } else if (sample.mbps != null && !sample.slow) {
                    lastReminder = null
                    warned = false
                }
                waitMs(15_000L)
            }
        }
    }
}
