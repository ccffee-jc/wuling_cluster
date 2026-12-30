package org.wulingcluster.theme

import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ComponentLibraryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val library by lazy { ComponentLibrary(tmp.root) }

    private val text = ThemeWidget(
        "speed", "车速", WidgetType.TEXT, 500, 200, 200, 80, binding = "speed_kmh", topSafety = true,
    )
    private fun theme(id: String, vararg nodes: ThemeWidget): ThemePackage {
        val dir = File(tmp.root, "themes/$id").apply { mkdirs() }
        return ThemePackage(ThemeManifest(id, "主题 $id"), nodes.toList(), dir.absolutePath)
    }

    private fun ThemePackage.write(path: String, value: String) =
        File(rootDirPath, path).apply { parentFile!!.mkdirs(); writeText(value) }

    private fun ThemePackage.contents() = assets().associateBy { File(rootDirPath, it).readText() }

    @Test fun saveSingleNodeAndNestIndependentCopies() {
        val source = theme("original", text.copy(anchor = 3))
        library.save(source, text.id, "大号车速")
        val saved = library.list().single()
        val root = saved.widgets.first()
        assertEquals(WidgetType.GROUP, root.type)
        assertEquals(0, root.x)
        assertEquals(0, root.y)
        assertEquals(200, saved.manifest.width)
        assertEquals(80, saved.manifest.height)
        assertEquals(setOf(root.id), saved.componentRoots)
        assertEquals(root.id, saved.widgets.last().parentId)
        assertEquals(0, saved.widgets.last().anchor)
        assertEquals("speed_kmh", saved.widgets.last().binding)
        val first = library.insert(theme("target"), saved)
        val second = library.insert(first, saved, first.widgets.first().id)
        assertEquals(4, second.scene.nodes.size)
        assertEquals(2, second.componentRoots.size)
        assertEquals(first.widgets.first().id, second.widgets[2].parentId)
        assertEquals(540, second.scene.world.getValue(second.widgets.last().id).x)
        assertEquals(200, second.scene.world.getValue(second.widgets.last().id).y)
        assertTrue(second.widgets.none { it.id in saved.scene.nodes })
        assertTrue(library.delete(saved.manifest.id))
        assertTrue(library.list().isEmpty())
        assertEquals("车速", second.widgets.last().label)
    }

    @Test fun oversizedComponentsFitAndRepeatedSlotNamesRemainUnique() {
        val group = ThemeWidget("group", "组", WidgetType.GROUP, 0, 0, 800, 400)
        val slot = ThemeWidget("slot", "中心视频", WidgetType.VIDEO_SLOT, 40, 20, 720, 360,
            parentId = group.id, slotName = "center")
        val template = library.save(theme("source", group, slot), "group", "中心视频")
        val space = library.workspace(null)
        val parent = space.widgets.first().id
        val first = library.insert(space, template, parent)
        val second = library.insert(first, template, parent)
        assertEquals(400, second.widgets[1].width)
        assertEquals(200, second.widgets[1].height)
        assertEquals(20, second.widgets[2].x)
        assertEquals(360, second.widgets[2].width)
        assertEquals("center", second.widgets[2].slotName)
        assertEquals("center_2", second.widgets[4].slotName)
        val nested = library.save(second, parent, "组合视频")
        assertEquals(3, nested.componentRoots.size)
        assertTrue(nested.componentDesign.keys.all { it in nested.scene.nodes })
        val placed = library.insert(theme("other"), nested)
        assertEquals(3, placed.componentRoots.size)
        assertTrue(placed.componentDesign.keys.all { it in placed.scene.nodes })
        library.discardWorkspace(second)
        assertFalse(File(space.rootDirPath).exists())
    }

    @Test fun workspaceEditCancellationAndFailedReplacementKeepOriginal() {
        val src = theme("src", text)
        val saved = library.save(src, text.id, "原版")
        val draft = library.workspace(saved)
        val dir = File(draft.rootDirPath)
        assertEquals(File(tmp.root, "themes/${draft.manifest.id}"), dir)
        assertTrue(dir.name.startsWith("."))
        library.discardWorkspace(draft.copy(rootDirPath = src.rootDirPath))
        library.discardWorkspace(src)
        assertTrue(dir.isDirectory)
        assertTrue(File(src.rootDirPath).isDirectory)
        val missing = draft.copy(widgets = draft.widgets.map { it.copy(assetDark = "assets/missing.png") })
        assertThrows(IllegalArgumentException::class.java) {
            library.save(missing, draft.widgets.first().id, "缺失素材", saved.manifest.id)
        }
        assertEquals("原版", library.list().single().manifest.name)
        library.discardWorkspace(draft)
        assertFalse(dir.exists())
        assertThrows(IllegalArgumentException::class.java) { library.delete("../themes/src") }
        val next = library.workspace(saved)
        val changed = library.save(next, next.widgets.first().id, "新版", saved.manifest.id)
        library.discardWorkspace(next)
        assertEquals(saved.manifest.id, changed.manifest.id)
        assertEquals("新版", library.list().single().manifest.name)
    }

    @Test fun everyResourceTravelsWithItsNodeAndExportNeedsNoLibrary() {
        val group = ThemeWidget("group", "组合", WidgetType.GROUP, 10, 10, 400, 240)
        val skin = CarSkin.of(mapOf(
            "body" to "assets/body.png", "brake+tail" to "assets/combo.png",
            "front_left_close" to "assets/door.webp",
        ))
        val car = ClusterComponent.CAR.create("car", 1280, 480).copy(
            parentId = group.id, params = skin.params("""{"extra":7}"""), x = 12, y = 12, width = 80, height = 120,
        )
        val wall = Wallpaper(listOf(WallpaperRule(
            style = WallpaperStyle(kind = "video", asset = "videos/wall.mp4", poster = "assets/poster.jpg"),
            additionalStyles = listOf(WallpaperStyle(asset = "assets/wall.jpg")),
        )))
        val bg = ThemeWidget("bg", "背景", WidgetType.BACKGROUND, 0, 0, 400, 240, parentId = group.id,
            wallpaper = wall, zIndex = -1)
        val image = ThemeWidget("cover", "封面", WidgetType.IMAGE, 2, 5, 42, 42,
            parentId = group.id, assetDark = "assets/night.png", assetLight = "assets/day.png",
            dynamic = DYNAMIC_COVER, effects = WidgetEffects(states = listOf(
                StateStyle(conditions = listOf("night"), assetDark = "assets/state.png"),
            )),
        )
        val label = text.copy(parentId = group.id, x = 80, y = 120, fontPath = "fonts/user.otf")
        val src = theme("src", group, car, bg, image, label, text.copy(id = "outside", fontPath = "fonts/missing.ttf"))
        val files = src.assets().filterNot { it == "fonts/missing.ttf" }.toSet()
        files.forEach { src.write(it, it) }
        val snapshot = library.save(src, "group", "带素材的组件")
        assertEquals(files, snapshot.contents().keys)
        File(src.rootDirPath).deleteRecursively()
        val workspace = library.workspace(library.list().single())
        library.delete(snapshot.manifest.id)
        val target = theme("destination")
        val conflict = target.write("assets/night.png", "同名的其他素材")
        val inserted = library.insert(target, workspace)
        val repeated = library.insert(inserted, workspace)
        library.discardWorkspace(workspace)
        assertEquals("同名的其他素材", conflict.readText())
        assertEquals(files, inserted.contents().keys)
        assertEquals(inserted.assets(), repeated.assets())
        val copiedCar = inserted.widgets.first { it.component == ClusterComponent.CAR }
        assertEquals(7, copiedCar.paramsValue.int("extra", 0))
        assertEquals(3, copiedCar.carSkin!!.images.size)
        assertEquals(DYNAMIC_COVER, inserted.widgets.first { it.type == WidgetType.IMAGE }.dynamic)

        val archive = ThemeArchive(tmp.newFolder())
        val output = ByteArrayOutputStream()
        archive.exportZip(inserted, output)
        val restored = archive.importZip(output.toByteArray().inputStream())
        assertTrue(restored.componentRoots.isEmpty())
        assertTrue(restored.componentDesign.isEmpty())
        assertEquals(files, restored.contents().keys)
        assertEquals(inserted.widgets, restored.widgets)
    }

    @Test fun rejectsPathsEscapingTheSourceTree() {
        val outside = File(tmp.root, "themes/elsewhere.png")
        outside.parentFile!!.mkdirs()
        outside.writeText("unrelated")
        val malformed = theme("source", text.copy(assetDark = "assets/../../elsewhere.png"))
        assertThrows(IllegalArgumentException::class.java) {
            library.save(malformed, text.id, "错误素材")
        }
        assertTrue(library.list().isEmpty())
        assertEquals("unrelated", outside.readText())
    }

    @Test fun fitInThemeUsesAllPagesAndKeepsAnchoredChildrenInPlace() {
        val parent = ThemeWidget("p", "外层", WidgetType.GROUP, 120, 50, 600, 300)
        val root = parent.copy(id = "root", x = 11, y = -21, width = 500, height = 200, parentId = "p", anchor = 4)
        val nested = root.copy(id = "sub", x = 23, y = 5, width = 120, height = 115, parentId = "root", anchor = 8)
        val first = text.copy(x = 4, y = 10, width = 80, height = 40, parentId = "sub", anchor = 4)
        val second = text.copy(id = "other", x = -20, y = 8, parentId = "root", visible = false, pageFilter = 5)
        val original = theme("nested", parent, root, nested, first, second)
        val fit = original.fitComponentRoot("root")
        assertEquals(original.manifest, fit.manifest)
        for (node in listOf(parent, nested, first, second)) {
            assertEquals(original.scene.world[node.id], fit.scene.world[node.id])
        }
        val box = fit.scene.world.getValue("root")
        val a = fit.scene.world.getValue("speed")
        val b = fit.scene.world.getValue("other")
        assertEquals(b.x, box.x)
        assertEquals(b.y, box.y)
        assertEquals(a.x + a.width, box.x + box.width)
        assertEquals(a.y + a.height, box.y + box.height)
    }

    @Test fun fitWorkspaceMovesContentToOriginAndClampsSmallCanvas() {
        val empty = library.workspace(null)
        val rootId = empty.widgets.first().id
        assertThrows(IllegalArgumentException::class.java) { empty.fitComponentRoot(rootId) }
        val label = text.copy(parentId = rootId, x = 91, y = 17, width = 77, height = 16)
        val fitted = empty.copy(widgets = empty.widgets + label).fitComponentRoot(rootId)
        assertEquals(77, fitted.manifest.width)
        assertEquals(32, fitted.manifest.height)
        assertEquals(16, fitted.widgets.first().height)
        assertEquals(0, fitted.scene.world.getValue("speed").x)
        assertEquals(0, fitted.scene.world.getValue("speed").y)
        library.discardWorkspace(fitted)
    }

    @Test fun remappingStateImagesPreservesOriginalDesignGeometry() {
        val group = ThemeWidget("root", "状态图", WidgetType.GROUP, 0, 0, 400, 200)
        val layer = ThemeWidget("layer", "车灯", WidgetType.IMAGE, 51, 11, 45, 83, parentId = "root",
            effects = WidgetEffects(states = listOf(
                StateStyle(conditions = listOf("night"), assetDark = "assets/night.png", dx = 9),
            ), hideDefault = true),
        )
        val src = theme("states", group, layer)
        src.write("assets/night.png", "test")
        val smaller = src.resizeComponent("root", 100, 50, ComponentResize.FIT)
        val copy = library.save(smaller, "root", "状态图")
        assertTrue(copy.assets().single().startsWith("assets/shared/"))
        val pasted = library.insert(theme("other"), library.list().single())
        val restored = pasted.resizeComponent(pasted.widgets.first().id, 400, 200, ComponentResize.FIT)
        val item = restored.widgets.last()
        assertEquals(layer.x, item.x)
        assertEquals(layer.width, item.width)
        val state = requireNotNull(item.effects).states.single()
        assertEquals(9, state.dx)
        assertEquals(restored.assets().single(), state.assetDark)
    }

    @Test fun rejectedDeepInsertDoesNotLeaveResourcesBehind() {
        val src = theme("source", ThemeWidget("art", "图片", WidgetType.IMAGE, 0, 0, 48, 48,
            assetDark = "assets/night.png"))
        src.write("assets/night.png", "picture")
        val template = library.save(src, "art", "图片")
        val tree = (0..30).map { i ->
            ThemeWidget("g$i", "组", WidgetType.GROUP, 0, 0, 100, 100, parentId = if (i == 0) "" else "g${i - 1}")
        }
        val target = theme("destination", *tree.toTypedArray())
        val before = target.write("assets/existing.png", "existing")
        assertThrows(IllegalArgumentException::class.java) { library.insert(target, template, "g30") }
        assertEquals(listOf(before), File(target.rootDirPath).walkTopDown().filter { it.isFile }.toList())
    }
}
