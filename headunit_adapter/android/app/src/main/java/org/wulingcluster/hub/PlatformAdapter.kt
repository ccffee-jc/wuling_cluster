package org.wulingcluster.hub

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.Settings
import java.io.File
import org.wulingcluster.protocol.*
import org.wulingcluster.theme.TargetProfile

// Debug-only package can run beside a normal installation on a simulator bench.
internal fun Context.clusterPort(port: Int) = if (packageName.endsWith(".studiotest")) port + 10000 else port

/** 主题预览、车模素材与商店共用的车型。协议候选档案不作为发布目标。 */
internal val themeVehicleModels = mapOf(
    "F510S" to "星光 S", "F510C" to "星光", "F410S" to "宝骏云海", "EQ100" to "宝骏云朵",
)

interface PlatformAdapter {
    val profile: TargetProfile

    /** 多固件车型档案：TargetRegistry.AUTO 或具体 InstrumentTarget.id。 */
    val targetSelection: String get() = TargetRegistry.AUTO
    fun selectTarget(id: String) {}

    /** 高德车机版协议模式：auto / 9.1 / 9.5。 */
    val amapProtocolMode: String get() = "auto"
    fun selectAmapProtocolMode(mode: String) {}

    fun connect(listener: VehicleAdapterListener): VehicleAdapter

    fun folders(kind: String): List<File>

    val leftOverlayDp: Int
    val topOverlayDp: Int
}

class AndroidHeadUnit(private val context: Context) : PlatformAdapter {
    private val prefs = context.getSharedPreferences("wuling_hub_multi_target", Context.MODE_PRIVATE)

    override var targetSelection: String
        get() {
            val v = prefs.getString("target_id", TargetRegistry.AUTO) ?: TargetRegistry.AUTO
            return TargetRegistry.byId(v)?.id ?: TargetRegistry.AUTO
        }
        set(value) {
            val normalized = TargetRegistry.byId(value)?.id ?: TargetRegistry.AUTO
            prefs.edit().putString("target_id", normalized).apply()
        }

    override fun selectTarget(id: String) {
        targetSelection = id
    }

    override var amapProtocolMode: String
        get() = prefs.getString("amap_protocol_version", "auto") ?: "auto"
        set(value) {
            val normalized = org.wulingcluster.hub.nav.AmapProtocolVersion.fromId(value).id
            prefs.edit().putString("amap_protocol_version", normalized).apply()
        }

    override fun selectAmapProtocolMode(mode: String) {
        amapProtocolMode = mode
    }

    // 主题页列表与原车实际翻页顺序独立，方向盘的分页顺序由协议层识别。
    override val profile: TargetProfile
        get() {
            val t = TargetRegistry.byId(targetSelection)
            return TargetProfile(
                id = t?.id ?: "MULTI_XG10",
                width = 1280,
                height = 480,
                pages = TargetRegistry.pages(t),
                lamps = TargetRegistry.lampLabels(),
            )
        }

    override fun connect(listener: VehicleAdapterListener) =
        F510sAdapter(
            port10010 = context.clusterPort(10010), port10011 = context.clusterPort(10011),
            listener = listener,
            elapsedMs = android.os.SystemClock::elapsedRealtime,
            targetSelection = { targetSelection },
            headUnitModelHint = TargetRegistry.headUnitHint(Build.MODEL, Build.DEVICE, Build.PRODUCT),
            pageCycleStore = object : PageCycleStore {
                override fun read(key: String) = prefs.getString(key, null)
                override fun write(key: String, value: String) {
                    prefs.edit().putString(key, value).apply()
                }
            },
            oemHoldStore = object : OemHoldStore {
                // Android 和仪表一起重启时，两个相对时钟之差可能完全不变。
                private val boot = try {
                    Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
                } catch (_: SecurityException) {
                    -1
                }

                override var hold: OemHold?
                    get() {
                        if (prefs.getInt("oem_hold_boot", -1) != boot) return null
                        val id = prefs.getString("oem_hold_instrument", null) ?: return null
                        return OemHold(id, prefs.getLong("oem_hold_host_ms", -1), prefs.getLong("oem_hold_tick", -1))
                    }
                    set(value) {
                        if (value == null) {
                            prefs.edit().remove("oem_hold_boot").remove("oem_hold_instrument").remove("oem_hold_host_ms")
                                .remove("oem_hold_tick").apply()
                        } else {
                            prefs.edit().putInt("oem_hold_boot", boot).putString("oem_hold_instrument", value.instrument)
                                .putLong("oem_hold_host_ms", value.hostMs)
                                .putLong("oem_hold_tick", value.instrumentMs).apply()
                        }
                    }
            },
        )

    override val leftOverlayDp: Int
        get() = if (android.os.Build.MODEL == "spm8666p2_64_car") 144 else 0

    override val topOverlayDp: Int
        get() =
            when (android.os.Build.MODEL) {
                "spm8666p2_64_car" -> 96
                "spm8666p2_64_mce" -> 64
                else -> 0
            }

    @Suppress("DEPRECATION")
    override fun folders(kind: String): List<File> {
        val sub = if (kind == "themes") "import_themes" else "import_assets/$kind"
        val dirs = mutableListOf<File>()
        for (base in context.getExternalFilesDirs(null).filterNotNull() + context.filesDir) {
            dirs += File(base, sub).apply { mkdirs() }
        }
        dirs += File(Environment.getExternalStorageDirectory(), "WulingCluster/$kind")
        dirs += Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        context
            .getSystemService(StorageManager::class.java)
            .storageVolumes
            .filter { it.isRemovable }
            .forEach { volume ->
                val root =
                    if (android.os.Build.VERSION.SDK_INT >= 30) volume.directory
                    else volume.uuid?.let { File("/storage", it) }
                if (root != null) {
                    dirs += root
                    dirs += File(root, "WulingCluster/$kind")
                }
            }
        return dirs.distinct()
    }
}
