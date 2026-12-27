package org.wulingcluster.theme

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 动态媒体组件（media.cover / media.cover_ambient）与玻璃描边字段的 schema 往返与图层判定。 */
class DynamicMediaThemeTest {
    private fun packageWith(vararg widgets: ThemeWidget) =
        ThemePackage(
            ThemeManifest(id = "music_dynamic_test", name = "动态媒体测试", width = 1280, height = 480, minRuntime = 2),
            widgets.toList(),
        )

    @Test
    fun sceneFormatRoundTripKeepsDynamicAndBorderFields() {
        val layout =
            JSONObject(
                """
                {"nodes":[
                  {"id":"bg","label":"动态底图","locked":true,"visible":true,"topSafety":false,"zIndex":0,
                   "transform":{"x":0,"y":0,"width":1280,"height":480,"anchor":0},
                   "components":[{"type":"BACKGROUND","dynamic":"media.cover_ambient","assetDark":"assets/stage_night.png","assetLight":"assets/stage_day.png","opacity":100}]},
                  {"id":"cover","label":"动态封面","locked":false,"visible":true,"topSafety":false,"zIndex":6,
                   "transform":{"x":56,"y":54,"width":296,"height":296,"anchor":0},
                   "components":[{"type":"IMAGE","dynamic":"media.cover","cornerRadius":28,"assetDark":"assets/cover.png","assetLight":"assets/cover.png","imageFit":"stretch","opacity":100}]},
                  {"id":"rail","label":"玻璃胶囊","locked":false,"visible":true,"topSafety":true,"zIndex":10,
                   "transform":{"x":16,"y":424,"width":1248,"height":56,"anchor":0},
                   "components":[{"type":"BACKGROUND","colorDark":"#14131C","colorLight":"#FFFFFF","opacity":58,"cornerRadius":28,
                    "borderColorDark":"#FFFFFF","borderColorLight":"#000000","borderOpacity":18,"borderWidth":1}]}
                ]}
                """.trimIndent()
            )
        val widgets = ThemePackage.parseWidgets(layout, 2)
        val byId = widgets.associateBy { it.id }
        assertEquals(DYNAMIC_COVER_AMBIENT, byId.getValue("bg").dynamic)
        assertEquals(DYNAMIC_COVER, byId.getValue("cover").dynamic)
        assertEquals(28f, byId.getValue("cover").cornerRadius)
        val rail = byId.getValue("rail")
        assertEquals(1f, rail.borderWidth)
        assertEquals(18, rail.borderOpacity)
        assertEquals("#FFFFFF", rail.borderColorDark)
        assertEquals("#000000", rail.borderColorLight)

        // 导出往返不丢字段
        val json = packageWith(*widgets.toTypedArray()).toLayoutJson()
        val yaml = json.toString()
        assertTrue(yaml.contains("\"dynamic\":\"media.cover_ambient\""))
        assertTrue(yaml.contains("\"borderWidth\""))
        val roundTrip = ThemePackage.parseWidgets(json, 2)
        assertEquals(widgets, roundTrip)
    }

    @Test
    fun dynamicWidgetsAreNeverBakedIntoStaticBaseLayer() {
        val pkg =
            packageWith(
                ThemeWidget("bg", "静态底", WidgetType.BACKGROUND, 0, 0, 1280, 480, zIndex = 0, colorDark = "#000000", colorLight = "#FFFFFF"),
                ThemeWidget("cover", "动态封面", WidgetType.IMAGE, 56, 54, 296, 296, zIndex = 6, dynamic = DYNAMIC_COVER, cornerRadius = 28f, assetDark = "assets/cover.png", assetLight = "assets/cover.png"),
                ThemeWidget("rail", "玻璃胶囊", WidgetType.BACKGROUND, 16, 424, 1248, 56, zIndex = 10, cornerRadius = 28f, borderWidth = 1f, borderOpacity = 18),
            )
        val compiled = ThemeCompiler.compile(pkg)
        val roles = compiled.layout(0, true)
        val index = compiled.nodes.withIndex().associate { it.value.widget.id to it.index }
        assertEquals(Layer.DRAW, roles[index.getValue("cover")])
        assertEquals(Layer.BASE, roles[index.getValue("bg")])
        assertEquals(Layer.BASE, roles[index.getValue("rail")])
        assertTrue(pkg.usesMediaCover)
        assertFalse(pkg.usesMediaAmbient)

        // 全屏动态氛围底图（media.cover_ambient）同样不得进入静态底层
        val ambientPkg =
            packageWith(
                ThemeWidget("bg", "动态底图", WidgetType.BACKGROUND, 0, 0, 1280, 480, zIndex = 0, dynamic = DYNAMIC_COVER_AMBIENT, assetDark = "assets/stage_night.png", assetLight = "assets/stage_day.png"),
            )
        val ambientCompiled = ThemeCompiler.compile(ambientPkg)
        assertEquals(Layer.DRAW, ambientCompiled.layout(0, true)[0])
        assertTrue(ambientPkg.usesMediaAmbient)
        assertFalse(ambientPkg.usesMediaCover)
        assertFalse(ambientPkg.usesMusicWidgets)
        val staticPkg = packageWith(ThemeWidget("bg", "静态背景", WidgetType.BACKGROUND, 0, 0, 1280, 480, zIndex = 0, colorDark = "#000000", colorLight = "#FFFFFF"))
        assertFalse(staticPkg.usesMediaAmbient)
        assertFalse(staticPkg.usesMediaCover)
    }
}
