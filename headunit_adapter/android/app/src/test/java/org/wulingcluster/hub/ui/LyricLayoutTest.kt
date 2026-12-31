package org.wulingcluster.hub.ui

import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.wulingcluster.theme.*

class LyricLayoutTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun template(kind: ClusterComponent = ClusterComponent.LYRICS) = OfficialTemplates.create(kind)
    private fun layout(doc: ThemePackage): LyricLayout {
        val current = doc.widgets.single { it.lyricOffset == 0 }
        return LyricLayout.from(doc, setOf(current.parentId))
    }

    @Test fun threeTemplatesKeepTheirLayoutUntilChangedAndFitFiveLinesWithoutMovingSiblings() {
        for (kind in listOf(ClusterComponent.NAV_BAY, ClusterComponent.LYRICS, ClusterComponent.MUSIC)) {
            val doc = template(kind)
            val layout = layout(doc)
            assertEquals(doc, layout.arrange(layout.initial).doc)
            val output = layout.arrange(LyricLayoutOptions(2, 2, fade = true))
            assertEquals(2, output.added)
            assertEquals(0, output.removed)
            val lines = output.doc.widgets.filter { it.lyricOffset != null }
            assertEquals((-2..2).toList(), lines.map { it.lyricOffset })
            assertEquals(listOf(60, 80, 100, 80, 60), lines.map { it.opacity })
            assertEquals(1, lines.count { it.lyricOverflow == LyricOverflow.SYNC })
            assertEquals(layout.current.id, lines[2].id)
            val group = output.doc.scene.world.getValue(output.groupId)
            val world = lines.map { output.doc.scene.world.getValue(it.id) }
            assertTrue(world.first().y >= group.y)
            assertTrue(world.last().y + world.last().height <= group.y + group.height)
            assertTrue(world.zipWithNext().all { (a, b) -> a.y + a.height + 2 == b.y })
            for (node in doc.widgets.filter { it.parentId != group.id })
                assertEquals(node, output.doc.scene.nodes[node.id])
        }
    }

    @Test fun isolatedComponentCanGrowButWordsOutsideDashboardAreRejected() {
        val doc = template()
        val layout = layout(doc)
        val nine = LyricLayoutOptions(4, 4, gap = 4, grow = true)
        assertThrows(IllegalArgumentException::class.java) { layout.arrange(nine) }
        val output = layout.arrange(nine, layout.group.id)
        assertEquals(output.naturalHeight, output.doc.manifest.height)
        assertEquals(9, output.doc.widgets.count { it.lyricOffset != null })
        val bay = template(ClusterComponent.NAV_BAY)
        assertThrows(IllegalArgumentException::class.java) {
            layout(bay).arrange(LyricLayoutOptions(2, 2, grow = true))
        }
    }

    @Test fun singleLineCanExpandAgainAndOneUndoRestoresRemovedStylesAndIds() {
        val source = template(ClusterComponent.NAV_BAY)
        val s = StudioState(source)
        val one = layout(s.doc).arrange(LyricLayoutOptions(0, 0))
        s.change(one.doc, setOf(one.groupId))
        assertEquals(1, s.doc.widgets.count { it.lyricOffset != null })
        val again = layout(s.doc).arrange(LyricLayoutOptions(1, 3))
        val rows = again.doc.widgets.filter { it.lyricOffset != null }
        assertEquals((-1..3).toList(), rows.map { it.lyricOffset })
        for (row in rows.filter { it.lyricOffset != 0 }) {
            assertEquals("has:" + Signals.wire(row.binding), row.condition)
            assertNull(row.effects)
        }
        s.history(true)
        assertEquals(source, s.doc)
        s.history(false)
        assertEquals(one.doc.widgets, s.doc.widgets)
    }

    @Test fun legacySiblingsAreGroupedLocallyWhileOtherLabelsAndLocksAreRespected() {
        val base = template(ClusterComponent.NAV_BAY)
        val group = layout(base).group.id
        val old = base.ungroup(group)
        val oldCurrent = old.widgets.single { it.lyricOffset == 0 }
        val migrated = LyricLayout.from(old, setOf(oldCurrent.id))
        assertTrue(migrated.grouped)
        val res = migrated.arrange(migrated.initial)
        for (w in old.widgets) {
            val before = old.scene.world.getValue(w.id)
            val after = res.doc.scene.world.getValue(w.id)
            assertEquals(before.copy(parentId = after.parentId), after)
        }
        val locked = old.copy(widgets = old.widgets.map {
            if (it.lyricOffset == -1) it.copy(locked = true) else it
        })
        assertThrows(IllegalArgumentException::class.java) { LyricLayout.from(locked, setOf(oldCurrent.id)) }
        val subset = old.widgets.filter { it.lyricOffset != null }.map { it.id }.toSet()
        val multi = LyricLayout.from(old, subset).arrange(LyricLayoutOptions(2, 2))
        assertEquals(old.scene.nodes["music_no_lyrics"], multi.doc.scene.nodes["music_no_lyrics"])
    }

    @Test fun switchingSourcePreservesFormatsAndOnlyChangesMatchingPresenceGuards() {
        val bay = layout(template(ClusterComponent.NAV_BAY))
        val a = bay.current.copy(format = "♪ %s")
        val b = a.bindText(LyricBindings.key(4))
        assertEquals("has:media.lyric_next_4", b.condition)
        assertEquals(a.format, b.format)
        assertFalse(b.effects?.motions.orEmpty().any { it.kind == EffectKind.SCROLL })
        val custom = b.copy(condition = "day").bindText(LyricBindings.key(-2))
        assertEquals("day", custom.condition)
        assertEquals("", a.withLyricOverflow(LyricOverflow.FIT).visual)
        val dots = custom.withLyricOverflow(LyricOverflow.ELLIPSIS)
        assertEquals("ellipsis", dots.overflow)
        assertEquals("fit", dots.bindText("media_title").overflow)
        assertEquals("fit", dots.withLyricOverflow(LyricOverflow.LOOP).overflow)
        assertThrows(IllegalArgumentException::class.java) { dots.withLyricOverflow(LyricOverflow.SYNC) }
    }

    @Test fun changingColourAloneKeepsSpacingAndARepeatedApplyIsStable() {
        val doc = template()
        val group = layout(doc)
        val styled = group.arrange(group.initial.copy(activeLight = "#567890"))
        assertEquals(group.current.copy(colorLight = "#567890"), styled.doc.scene.nodes[group.current.id])
        val changed = group.arrange(LyricLayoutOptions(1, 2, gap = 6))
        val reopened = layout(changed.doc)
        assertEquals(6, reopened.initial.gap)
        assertEquals(changed.doc, reopened.arrange(reopened.initial).doc)
    }

    @Test fun nineRowsShareAsOrdinaryV2NodesAndKeepTheNewBindings() {
        val doc = template()
        val group = layout(doc)
        val expanded = group.arrange(LyricLayoutOptions(4, 4, grow = true), group.group.id)
        val archive = ThemeArchive(tmp.newFolder())
        val dest = ThemePackage(ThemeManifest("demo", "歌词验收"), listOf(
            ThemeWidget("speed", "车速", WidgetType.TEXT, 0, 0, 160, 80, binding = "speed_kmh", topSafety = true)
        ))
        val theme = ComponentLibrary(tmp.newFolder()).insert(dest, expanded.doc)
        assertTrue(theme.componentRoots.isNotEmpty())
        val data = ByteArrayOutputStream()
        archive.exportZip(theme, data)
        val restored = archive.importZip(data.toByteArray().inputStream())
        assertEquals(5, restored.manifest.minRuntime)
        assertEquals(10004, restored.manifest.minAppVersionCode)
        assertTrue(restored.componentRoots.isEmpty())
        assertTrue(restored.componentDesign.isEmpty())
        assertEquals((-4..4).toSet(), restored.widgets.mapNotNull { it.lyricOffset }.toSet())
    }
}
