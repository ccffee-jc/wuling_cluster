package org.wulingcluster.hub.ui

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.wulingcluster.theme.*
import java.io.ByteArrayOutputStream

class ComponentStudioTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun isolatedEditorCommitsOneStepAndPreservesTheAnchorAndOtherSiblings() {
        val root = ThemeWidget("g", "示例", WidgetType.GROUP, 45, 23, 400, 180, anchor = 4, pageFilter = 2)
        val a = ThemeWidget("a", "A", WidgetType.TEXT, 4, 0, 150, 45, parentId = "g")
        val b = a.copy(id = "b", x = 160)
        val outside = a.copy(id = "outside", parentId = "")
        val original = ThemePackage(ThemeManifest("test", "测试"), listOf(root, a, outside, b),
            componentRoots = setOf("g"))
        val s = StudioState(original)
        s.openComponent("g")
        val window = requireNotNull(s.session)
        val edit = StudioState(window.initial, window.rootId)
        assertEquals(400, edit.doc.manifest.width)
        assertEquals(0, edit.scene.world.getValue("g").x)
        assertFalse("outside" in edit.scene.nodes)
        edit.change(edit.doc.copy(widgets = edit.doc.widgets.filterNot { it.id == a.id }))
        edit.edit("b") { it.copy(fontSize = 40f) }
        assertEquals(original, s.doc)
        s.change(s.doc.applyComponentScope(edit.doc))
        assertEquals(listOf("g", "outside", "b"), s.doc.widgets.map { it.id })
        assertEquals(root, s.scene.nodes["g"])
        assertEquals(40f, s.scene.nodes.getValue("b").fontSize)
        s.history(true)
        assertEquals(original, s.doc)
        s.history(false)
        assertEquals(3, s.doc.widgets.size)
    }

    @Test fun nestedWorkspacesAndDraftRoundTripNeverRequireATemplateAtRuntime() {
        val storage = temp.newFolder()
        val archive = ThemeArchive(storage)
        val library = ComponentLibrary(storage)
        val id = "new_dashboard"
        val dir = storage.resolve(id).also { it.mkdirs() }
        val target = ThemePackage(ThemeManifest(id, "新主题"), emptyList(), dir.absolutePath)
        val workspace = library.workspace(null)
        val root = workspace.widgets.first().id
        val state = StudioState(workspace, root)
        val item = library.insert(state.doc, OfficialTemplates.create(ClusterComponent.MUSIC), root)
        state.inserted(item, 1)
        val album = state.doc.widgets.first { it.dynamic == DYNAMIC_COVER }
        state.edit(album.id) { it.copy(cornerRadius = 7f) }
        val saved = library.save(state.doc, root, "播放器")
        library.discardWorkspace(workspace)
        val inserted = library.insert(target, saved)
        val s = StudioState(inserted)
        s.speedGroup()
        val draft = archive.save(s.doc)
        assertEquals(2, draft.componentRoots.size)
        assertEquals(draft, archive.load(dir))
        assertTrue(library.delete(saved.manifest.id))
        val zip = ByteArrayOutputStream()
        archive.exportZip(archive.load(dir), zip)
        val reloaded = archive.importZip(zip.toByteArray().inputStream())
        assertTrue(reloaded.componentRoots.isEmpty())
        assertTrue(reloaded.componentDesign.isEmpty())
        assertEquals(draft.widgets, reloaded.widgets)
        assertEquals(7f, reloaded.widgets.first { it.dynamic == DYNAMIC_COVER }.cornerRadius)
        assertTrue(reloaded.scene.problems(TargetProfile("F510S", 1280, 480, listOf(0), emptyMap())).isEmpty())
    }

    @Test fun newSpeedGroupKeepsBothLabelsLegibleOnAnUnpaintedDayCanvas() {
        val background = component(WidgetType.BACKGROUND, 1280, 480)
        val shadow = background.copy(visual = "native.car.shadow", width = 144, height = 29)
        fun labels(vararg existing: ThemeWidget): List<ThemeWidget> {
            val s = StudioState(ThemePackage(ThemeManifest("test", "测试"), existing.toList()))
            s.speedGroup()
            return s.doc.widgets.filter { it.type == WidgetType.TEXT }.also { assertEquals(2, it.size) }
        }
        for (items in listOf(labels(), labels(shadow), labels(background.copy(condition = "night")))) {
            assertTrue(items.all { it.colorLight == it.colorDark && it.colorLight == "#E8EDF4" })
        }
        assertTrue(labels(background).all { it.colorLight == "#080D11" })
        assertTrue(labels(ClusterComponent.NAV_BACKDROP.create("nav", 1280, 480)).all { it.colorLight == "#080D11" })
    }

    @Test fun composeResizeAndExpandPreservesTheLiveSpeedGuard() {
        val s = StudioState(ThemePackage(ThemeManifest("test", "测试"), emptyList()))
        s.speedGroup()
        s.combine("时速表")
        val id = s.doc.componentRoots.single()
        s.resize(id, width = 300)
        assertEquals(225, s.scene.nodes.getValue(id).height)
        assertEquals(135f, s.doc.widgets.single { it.binding == "speed_kmh" }.fontSize)
        val profile = TargetProfile("F510S", 1280, 480, listOf(0, 1), emptyMap())
        assertEquals(emptyList<String>(), s.scene.problems(profile))
        s.edit(id) { it.copy(pageFilter = 1) }
        assertTrue(s.scene.problems(profile).any { it.contains("车速") })
        s.history(true)
        val widgets = s.doc.widgets
        s.lampsOnly = true
        s.treeQuery = "speed"
        s.folds += id
        s.expand(id)
        assertFalse(id in s.folds)
        assertFalse(s.lampsOnly)
        assertTrue(s.treeQuery.isEmpty())
        assertEquals(widgets, s.doc.widgets)
        assertTrue(s.doc.componentRoots.isEmpty())
        s.history(true)
        assertTrue(id in s.doc.componentRoots)
    }
}
