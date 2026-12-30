package org.wulingcluster.theme

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.wulingcluster.sdk.StandardVehicleState

class ComponentGroupsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val manifest = ThemeManifest("draft", "编辑测试")
    private val group = ThemeWidget("g", "仪表", WidgetType.GROUP, 10, 23, 101, 53)
    private val speed = ThemeWidget(
        "speed", "车速", WidgetType.TEXT, 3, -2, 67, 33,
        parentId = group.id, anchor = 4, fontSize = 21f, binding = "speed_kmh", topSafety = true,
    )
    private val frame = ThemeWidget(
        "frame", "边框", WidgetType.BACKGROUND, 0, 0, 101, 53, parentId = group.id,
        cornerRadius = 13f, borderWidth = 1.5f, stroke = 3f, zIndex = -1,
    )
    private fun component() = ThemePackage(manifest, listOf(group, frame, speed))
        .combineComponent(setOf(group.id), "unused", "车速组件")

    @Test fun markExistingGroupAndNestCopyAndReleaseIt() {
        val pkg = component()
        assertEquals(3, pkg.widgets.size)
        assertEquals(setOf("g"), pkg.componentRoots)
        assertEquals("车速组件", pkg.scene.nodes.getValue("g").label)
        val nested = pkg.combineComponent(setOf("g"), "parent", "外层")
        assertEquals(setOf("g", "parent"), nested.componentRoots)
        assertEquals(pkg.scene.world["speed"], nested.scene.world["speed"])
        val duplicate = nested.duplicate(setOf("parent"))
        assertEquals(4, duplicate.componentRoots.size)
        assertEquals(8, duplicate.scene.nodes.size)
        val released = nested.expandComponent("parent")
        assertEquals(nested.widgets, released.widgets)
        assertEquals(setOf("g"), released.componentRoots)
        val ungrouped = nested.ungroup("parent")
        assertEquals(pkg.widgets, ungrouped.widgets)
        assertEquals(pkg.componentRoots, ungrouped.componentRoots)
        val removed = nested.copy(widgets = emptyList()).cleanComponentMetadata()
        assertTrue(removed.componentRoots.isEmpty())
    }

    @Test fun singleChildStaysUnderItsOriginalParent() {
        val pkg = component()
        val child = pkg.combineComponent(setOf("speed"), "child", "数字")
        assertEquals("g", child.scene.nodes.getValue("child").parentId)
        val before = pkg.scene.world.getValue("speed")
        assertEquals(before.copy(parentId = "child"), child.scene.world.getValue("speed"))
        assertThrows(IllegalArgumentException::class.java) {
            pkg.combineComponent(setOf("speed", "frame"), "invalid", "包含锁定图片")
        }
    }

    @Test fun ungroupCarriesVisibilityAndSafetyToChildOrRejectsConflictingRules() {
        val parent = group.copy(id = "parent", opacity = 75)
        val filtered = group.copy(
            topSafety = true, parentId = parent.id, opacity = 53, condition = "night", pageFilter = 4,
        )
        val text = speed.copy(topSafety = false, opacity = 85)
        val pkg = ThemePackage(manifest, listOf(parent, filtered, text))
        val old = pkg.scene.world.getValue("speed")
        val result = pkg.ungroup("g").scene.world.getValue("speed")
        assertEquals(old.copy(parentId = parent.id, condition = "night", pageFilter = 4), result)
        val conflict = pkg.copy(widgets = listOf(parent, filtered, text.copy(condition = "gear:D")))
        assertThrows(IllegalArgumentException::class.java) { conflict.ungroup("g") }
    }

    @Test fun collectingAcrossParentsPreservesInheritedVisibilityLayerOrderAndCoordinates() {
        val common = group.copy(id = "base", width = 420, height = 200, opacity = 80, anchor = 4)
        val a = group.copy(id = "a", condition = "gear:D", pageFilter = 2, parentId = common.id, topSafety = true)
        val b = group.copy(id = "b", opacity = 75, x = -5, anchor = 8, parentId = common.id)
        val nodes = listOf(
            common, a, b,
            speed.copy(parentId = a.id, topSafety = false, anchor = 8),
            speed.copy(id = "trip", parentId = b.id, opacity = 78),
            speed.copy(id = "gear", parentId = a.id, anchor = 2),
        )
        val pkg = ThemePackage(manifest, nodes)
        val keys = setOf("speed", "trip", "gear")
        val combined = pkg.combineComponent(keys, "merged", "组合")
        assertEquals(common.id, combined.scene.nodes.getValue("merged").parentId)
        assertEquals(
            pkg.scene.ordered.map { it.id }.filter { it in keys },
            combined.scene.ordered.map { it.id }.filter { it in keys },
        )
        val on = StandardVehicleState(gear = "D", curPage = 2)
        val cases = listOf(on, on.copy(gear = "P"), on.copy(curPage = 4))
        for (key in keys) {
            val old = pkg.scene.world.getValue(key)
            val new = combined.scene.world.getValue(key)
            assertEquals(old.copy(parentId = new.parentId), new)
            assertTrue(combined.scene.isChild(key, "merged"))
            for (s in cases) assertEquals(pkg.scene.shown(old, s), combined.scene.shown(new, s))
        }
    }

    @Test fun fitAndStretchScaleAnchorsTypographyAndBordersAndFrameOnlyAdjustsContainer() {
        val pkg = component()
        val larger = pkg.resizeComponent("g", 202, 111, ComponentResize.FIT)
        assertEquals(106, larger.scene.nodes.getValue("g").height)
        assertEquals(42f, larger.scene.nodes.getValue("speed").fontSize)
        assertEquals(26f, larger.scene.nodes.getValue("frame").cornerRadius)
        assertEquals(3f, larger.scene.nodes.getValue("frame").borderWidth)
        assertEquals(6f, larger.scene.nodes.getValue("frame").stroke)
        val old = pkg.scene.world.getValue("speed")
        val new = larger.scene.world.getValue("speed")
        assertEquals((old.x - group.x) * 2, new.x - group.x)
        assertEquals((old.y - group.y) * 2, new.y - group.y)
        val wide = larger.resizeComponent("g", 303, 53, ComponentResize.STRETCH)
        assertEquals(201, wide.scene.nodes.getValue("speed").width)
        assertEquals(33, wide.scene.nodes.getValue("speed").height)
        assertEquals(21f, wide.scene.nodes.getValue("speed").fontSize)
        val adjusted = wide.resizeComponent("g", 400, 200, ComponentResize.FRAME)
        assertEquals(wide.widgets.drop(1), adjusted.widgets.drop(1))
        assertEquals(100, adjusted.resizeComponent("g", 200, 111, ComponentResize.FIT).widgets.first().height)
    }

    @Test fun localPrecisionSurvivesAutosaveAndSmallSizesButEditsWin() {
        val archive = ThemeArchive(tmp.root)
        val dir = File(tmp.root, manifest.id)
        val effect = WidgetEffects(states = listOf(StateStyle(conditions = listOf("night"), dx = 3, fontSize = 17f)))
        val pkg = ThemePackage(manifest, listOf(group, frame, speed.copy(binding = "", effects = effect)), dir.path)
            .combineComponent(setOf("g"), "unused", "组件")
        val reduced = listOf(47, 9, 1, 34, 55, 37).fold(pkg) { p, width ->
            p.resizeComponent("g", width, 1, ComponentResize.FIT)
        }
        val saved = archive.save(reduced)
        val reopened = archive.load(dir)
        assertEquals(saved.componentRoots, reopened.componentRoots)
        assertEquals(saved.componentDesign, reopened.componentDesign)
        val full = reopened.resizeComponent("g", 101, 1, ComponentResize.FIT)
        assertEquals(pkg.widgets, full.widgets)
        val changed = full.copy(widgets = full.widgets.map { if (it.id == "speed") it.copy(fontSize = 35f) else it })
        assertEquals(70f, changed.resizeComponent("g", 202, 1, ComponentResize.FIT).widgets.last().fontSize)
    }

    @Test fun halfPixelEdgesStayInsideNestedFramesWithoutChangingIntentionalOverflow() {
        val outer = group.copy(width = 100, height = 100)
        val inner = group.copy(id = "inner", x = 1, y = 1, width = 99, height = 99, parentId = "g")
        val text = speed.copy(parentId = inner.id, x = 75, y = 75, anchor = 0, width = 24, height = 24)
        val outside = text.copy(id = "other", x = -8, y = -8)
        val pkg = ThemePackage(manifest, listOf(text, outside, inner, outer), componentRoots = setOf("g", "inner"))
        val half = pkg.resizeComponent("g", 50, 50, ComponentResize.FIT)
        val new = half.scene.world.getValue("speed")
        assertEquals(outer.x + 50, new.x + new.width)
        assertEquals(outer.y + 50, new.y + new.height)
        assertEquals(-4, half.scene.nodes.getValue("other").x)
        assertEquals(pkg.widgets, half.resizeComponent("g", 100, 100, ComponentResize.FIT).widgets)
    }

    @Test fun archiveAndVariantsRetainOrdinaryNodesOnly() {
        val archive = ThemeArchive(tmp.root)
        val dir = File(tmp.root, manifest.id)
        val variant = File(dir, "variants/s.json")
        assertTrue(variant.parentFile!!.mkdirs())
        val source = component().resizeComponent("g", 202, 1, ComponentResize.FIT)
        variant.writeText(source.toLayoutJson().put("width", 1280).put("height", 480).toString())
        val pkg = archive.save(source.copy(
            rootDirPath = dir.path, manifest = manifest.copy(variants = mapOf("F510S" to "variants/s.json")),
        ))
        assertTrue(pkg.variant("F510S").componentRoots.isEmpty())
        assertTrue(pkg.variant("F510S").componentDesign.isEmpty())
        val bytes = ByteArrayOutputStream().also { archive.exportZip(pkg, it) }.toByteArray()
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                assertFalse(entry.name == "project.json")
                val text = String(zip.readBytes())
                assertFalse("componentRoots" in text || "componentDesign" in text || "\"editor\"" in text)
            }
        }
        val imported = archive.importZip(bytes.inputStream())
        assertEquals(pkg.widgets, imported.widgets)
        assertTrue(imported.componentRoots.isEmpty())
        assertTrue(imported.componentDesign.isEmpty())
        assertEquals(setOf("g"), archive.load(dir).componentRoots)
    }
}
