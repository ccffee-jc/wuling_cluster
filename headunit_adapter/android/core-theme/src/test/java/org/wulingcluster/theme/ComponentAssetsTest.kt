package org.wulingcluster.theme

import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.ClusterComponent.*

class ComponentAssetsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun everyRegisteredTemplateReadsItsRealPackagedLayoutAndRoundTrips() {
        assertEquals(32, OfficialTemplates.kinds.size)
        for (kind in OfficialTemplates.kinds) {
            val folder = kind.name.lowercase()
            val json = requireNotNull(javaClass.getResourceAsStream(
                "/org/wulingcluster/theme/components/$folder/layout.json")).bufferedReader().use { it.readText() }
            val raw = ThemePackage.parseWidgets(parseThemeJson(json), 2)
            val template = OfficialTemplates.create(kind)
            assertEquals(kind.name, raw, template.widgets)
            assertEquals(WidgetType.GROUP, raw.first().type)
            assertEquals(kind.width, raw.first().width)
            assertEquals(kind.height, raw.first().height)
            assertEquals(setOf(raw.first().id), template.componentRoots)
            assertEquals(raw, ThemePackage.parseWidgets(template.toLayoutJson(), 2))
            assertFalse(template.widgets.isEmpty())
            assertNotSame(template, OfficialTemplates.create(kind))
        }
        assertEquals(40, ComponentAssets.layout(NAV_LIMIT, "compact").root.width)
        for (kind in listOf(NAV_TRIP, NAV_SERVICE))
            assertEquals(28, ComponentAssets.layout(kind, "footer").root.height)
    }

    @Test fun pureJsonCardCanBeInsertedAndSharedWithoutLibraryMetadata() {
        val library = ComponentLibrary(tmp.newFolder())
        val template = OfficialTemplates.bundled(tmp.newFolder()).single { it.manifest.id == "template_alert_summary" }
        assertEquals(ComponentGroup.SAFETY, OfficialTemplates.groupOf(template))
        assertTrue(template.components.isEmpty())
        val speed = ThemeWidget("speed", "车速", WidgetType.TEXT, 2, 4, 155, 60, binding = "speed_kmh", topSafety = true)
        val doc = ThemePackage(ThemeManifest("demo", "测试"), listOf(speed), tmp.newFolder().absolutePath)
        val added = library.insert(doc, template)
        val copy = library.insert(added, template)
        assertEquals(2, copy.componentRoots.size)
        assertEquals(2, copy.widgets.count { it.binding == "alert.title" })
        assertTrue(copy.widgets.none { it.id in template.scene.nodes })
        val archive = ThemeArchive(tmp.newFolder())
        val data = ByteArrayOutputStream()
        archive.exportZip(added, data)
        val received = archive.importZip(data.toByteArray().inputStream())
        assertTrue(received.componentRoots.isEmpty() && received.componentDesign.isEmpty())
        assertEquals(added.widgets, received.widgets)
        assertEquals(4, received.manifest.minRuntime)
        val old = BindingFrame.current
        try {
            val frame = LiveScene(received)
            val car = StandardVehicleState(modelId = "F510S", vehicleFresh = true)
            assertTrue(frame.update(car, 1000))
            assertEquals(listOf(speed.id), frame.safety.map { it.id })
            val fault = car.copy(activeLamps = listOf("vehicle_fault"))
            assertTrue(frame.update(fault, 1100))
            val first = frame.safety.single { it.binding == "alert.item.0" }
            assertEquals("整车故障", resolveBindingText(first, fault))
            assertTrue(frame.update(fault.copy(vehicleFresh = false), 1200))
            assertEquals(listOf(speed.id), frame.safety.map { it.id })
        } finally { BindingFrame.current = old }
    }

    @Test fun bundledImagesBecomeIndependentProjectFiles() {
        val frame = ThemeWidget("frame", "示例", WidgetType.GROUP, 0, 0, 128, 64)
        val img = ThemeWidget("icon", "图标", WidgetType.IMAGE, 0, 0, 32, 32, parentId = frame.id,
            assetDark = "assets/night.png", assetLight = "assets/day.png")
        val raw = ThemePackage(ThemeManifest("test", "素材"), listOf(frame, img))
        val layout = ComponentAssets.decode(raw.toLayoutJson(), "sample")
        val dir = tmp.newFolder()
        val source = ComponentAssets.materialize(layout.doc, dir) { it.byteInputStream() }
        val target = ThemePackage(ThemeManifest("dashboard", "目标"), emptyList(), tmp.newFolder().path)
        val inserted = ComponentLibrary(tmp.newFolder()).insert(target, source)
        assertTrue(dir.deleteRecursively())
        assertEquals(raw.assets().toSet(), inserted.assets().map { File(target.rootDirPath, it).readText() }.toSet())
        assertTrue(inserted.assets().all { it.startsWith("assets/shared/") })
        assertThrows(IllegalArgumentException::class.java) {
            ComponentAssets.materialize(layout.doc, tmp.newFolder()) { null }
        }
    }

    @Test fun malformedRootsAndPathsAreRejected() {
        val frame = ThemeWidget("frame", "示例", WidgetType.GROUP, 0, 0, 128, 64)
        val base = ThemePackage(ThemeManifest("custom", "错误示例"), listOf(frame))
        for (nodes in listOf(emptyList(), listOf(frame.copy(locked = true)),
            listOf(frame, frame.copy(id = "second")), listOf(frame.copy(type = WidgetType.TEXT)))) {
            assertThrows(IllegalArgumentException::class.java) {
                ComponentAssets.decode(base.copy(widgets = nodes).toLayoutJson(), "bad")
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            ComponentAssets.decode(base.toLayoutJson(), "../bad")
        }
    }
}
