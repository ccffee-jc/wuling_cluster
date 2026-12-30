package org.wulingcluster.theme

import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.theme.ClusterComponent.*

class OfficialLayoutTest {
    private fun document(vararg parts: ThemeWidget) = ThemePackage(ThemeManifest("demo", "测试"), parts.toList())

    @Test fun compileAndDiagnosticsUseTheSameCachedLayoutWithoutChangingSavedNodes() {
        val source = NAV_BAY.create("bay", 1280, 480)
        val doc = document(source.copy(visible = false))
        val shape = doc.renderLayout
        assertSame(shape, doc.renderLayout)
        assertTrue(shape.widgets.size > 1)
        assertEquals(1, doc.toLayoutJson().getJSONArray("nodes").length())
        val plan = ThemeCompiler.compile(doc)
        assertTrue(plan.nodes.isEmpty())
        assertTrue(plan.skipped.isNotEmpty())
        val report = plan.report(doc, org.wulingcluster.sdk.StandardVehicleState(), emptyMap())
        assertEquals(shape.widgets.size, report.total)
        assertEquals(plan.skipped.size, report.removed)
        val changed = doc.copy(widgets = listOf(source))
        assertNotSame(shape, changed.renderLayout)
        val frame = LiveScene(changed)
        assertSame(changed, frame.theme)
        assertSame(changed.renderLayout, frame.renderLayout)
        assertTrue(frame.compiled.nodes.any { it.widget.binding == "media_artist" })
    }

    // Saved children have editable UUIDs and runtime children have ephemeral IDs. Compare
    // every other field, parent links and insertion order independently of those IDs.
    private fun tree(layout: ThemePackage): List<ThemeWidget> {
        val names = layout.widgets.mapIndexed { i, w -> w.id to i.toString() }.toMap()
        return layout.widgets.map { w ->
            w.copy(id = names.getValue(w.id), parentId = if (w.parentId.isEmpty()) "" else names.getValue(w.parentId))
        }
    }

    @Test fun staticAndEditableFormsUseTheSameTreeAtDefaultAndCustomSizes() {
        for (kind in OfficialTemplates.kinds) {
            val original = kind.create("source", 1280, 480)
            val custom = original.copy(width = 195, height = 97, accentColor = "#37AD82", modeTint = !original.modeTint)
            for (source in listOf(original, custom)) {
                val doc = document(source)
                val before = OfficialTemplates.renderLayout(doc)
                assertEquals(kind.name, WidgetType.GROUP, before.scene.nodes.getValue(source.id).type)
                assertTrue(kind.name, before.widgets.none(OfficialTemplates::isStatic))
                assertSame(before, OfficialTemplates.renderLayout(before))
                assertEquals(listOf(source), doc.widgets)
                assertTrue(doc.componentRoots.isEmpty() && before.componentRoots.isEmpty())
                val editable = OfficialTemplates.convert(doc, source.id, "F510S")
                val shared = document(*ThemePackage.parseWidgets(editable.toLayoutJson(), 2).toTypedArray())
                val after = OfficialTemplates.renderLayout(shared)
                assertEquals(kind.name, tree(before), tree(after))
            }
        }
    }

    @Test fun renderingRetainsAuthoredIdsExistingChildrenAndAllInheritedRules() {
        val parent = ThemeWidget("render_0", "外层", WidgetType.GROUP, 20, 30, 600, 300,
            locked = true, topSafety = true, condition = "night", opacity = 80)
        val source = NAV_BAY.create("x".repeat(256), 1280, 480).copy(
            parentId = parent.id, anchor = 4, x = 5, y = 2, label = "副舱", pageFilter = 2,
            condition = "gear:D", zIndex = 16, opacity = 50,
        )
        val existing = ThemeWidget("render_1", "自定义标记", WidgetType.TEXT, 40, 12, 32, 19,
            parentId = source.id, zIndex = 16)
        val doc = document(parent, source, existing)
        val projected = OfficialTemplates.renderLayout(doc)
        val scene = projected.scene
        val group = scene.nodes.getValue(source.id)
        assertEquals(source.label, group.label)
        assertEquals(source.anchor, group.anchor)
        assertEquals(source.condition, group.condition)
        assertEquals(source.pageFilter, group.pageFilter)
        assertEquals(40, scene.world.getValue(group.id).opacity)
        assertEquals(doc.scene.world.getValue(existing.id), scene.world.getValue(existing.id))
        assertEquals(existing, projected.widgets.last())
        assertTrue(scene.ordered.all { it.locked && it.topSafety })
        assertEquals(projected.widgets, OfficialTemplates.renderLayout(doc.copy()).widgets)
        assertEquals(projected.widgets.size, scene.nodes.size)
        assertThrows(IllegalArgumentException::class.java) { OfficialTemplates.convert(doc, source.id, "F510S") }
    }

    @Test fun nestedInstrumentsKeepRoadParametersAndTerminalParts() {
        val nav = NAVIGATION.create("nav", 1280, 480).copy(params = """{"roadDashCount":8}""")
        val doc = document(nav)
        val frame = OfficialTemplates.renderLayout(doc)
        val rows = frame.scene.ordered
        assertTrue(rows.filter { RoadLayer.of(it.visual) != null }.all { it.params == nav.params })
        assertEquals("", rows.single { it.visual == RoadTemplates.MESSAGES }.params)
        val road = rows.single { it.visual == RoadLayer.PAVEMENT.visual }
        val messages = rows.single { it.visual == RoadTemplates.MESSAGES }
        assertEquals(120, road.height)
        assertEquals(road.y, messages.y)
        assertEquals(48, messages.height)
        assertEquals(nav.params, rows.single { it.visual == NavigationPart.STANDBY }.params)
        assertTrue(rows.any { it.visual == BasicTemplates.NAV_ETA })
        assertTrue(rows.any { it.visual == BasicTemplates.LIMIT_LABEL })
        assertTrue(rows.any { it.binding == "nav.sapaName" })
        val originals = document(
            CAR.create("car", 1280, 480),
            SAFETY_BAR.create("lamps", 1280, 480).copy(visual = "native.safety.lamps"),
            NEEDLE.create("invalid", 1280, 480).copy(max = 0f),
            TRAIL.create("edited", 1280, 480).copy(effects = WidgetEffects()),
            NAV_BACKDROP.create("bg", 1280, 480),
        )
        assertSame(originals, OfficialTemplates.renderLayout(originals))
    }

    @Test fun onlyOverBudgetInstrumentsFallBackToTheirOriginalForm() {
        val large = NAV_BAY.create("bay", 1280, 480)
        val small = SEGMENTS.create("meter", 1280, 480)
        fun group(i: Int) = ThemeWidget("g$i", "组", WidgetType.GROUP, 0, 0, 300, 240)
        val full = document(large, small, *Array(997, ::group))
        val rendered = OfficialTemplates.renderLayout(full)
        assertEquals(1000, rendered.scene.nodes.size)
        assertEquals(large, rendered.widgets.first())
        assertEquals(WidgetType.GROUP, rendered.scene.nodes.getValue(small.id).type)
        val chain = Array(30) { i -> group(i).copy(parentId = if (i == 0) "" else "g${i - 1}") }
        val deep = document(*chain, large.copy(parentId = "g29"), small.copy(parentId = "g29"))
        val layout = OfficialTemplates.renderLayout(deep)
        assertEquals(NAV_BAY, layout.scene.nodes.getValue("bay").component)
        assertEquals(WidgetType.GROUP, layout.scene.nodes.getValue("meter").type)
        assertEquals(31, layout.scene.ancestors(layout.widgets.last().id).size)
    }
}
