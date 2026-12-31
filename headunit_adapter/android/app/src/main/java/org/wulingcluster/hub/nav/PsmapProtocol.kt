package org.wulingcluster.hub.nav

/** 两套公开 Binder 协议的编号不兼容。注册写入回调 Binder，注销均不带参数。 */
internal enum class PsmapCallback(val subscribe: Int, val unsubscribe: Int, val descriptor: String) {
    INFO(10, 11, "com.sgmw.navigation.NavigationInfoCallback"),
    WIDGET(28, 29, "com.sgmw.navigation.NaviWidgetInfoCallback"),
    SAPA(2, 3, "com.sgmw.navigation.NavigationServiceAreaCallback"),
    EXIT(4, 5, "com.sgmw.navigation.NavigationExportCallback"),

    DESAY_INFO(12, 13, "com.desaysv.navigation.NavigationInfoCallback"),
    DESAY_AREA(3, 4, "com.desaysv.navigation.NavigationServiceAreaCallback"),
    DESAY_EXIT(5, 6, "com.desaysv.navigation.NavigationExportCallback"),
    DESAY_TMC(15, 16, "com.desaysv.navigation.NavigationTmcCallback"),
    DESAY_SKIN(17, 18, "com.desaysv.navigation.SkinCallback"),
}

internal enum class PsmapProtocol(
    val descriptor: String,
    val base: List<PsmapCallback>,
    val optional: List<PsmapCallback>,
) {
    SGMW(NavigationEndpoint.CONTRACT, listOf(PsmapCallback.INFO, PsmapCallback.WIDGET),
        listOf(PsmapCallback.SAPA, PsmapCallback.EXIT)),
    DESAY(NavigationEndpoint.DESAY_CONTRACT, listOf(PsmapCallback.DESAY_INFO),
        listOf(PsmapCallback.DESAY_AREA, PsmapCallback.DESAY_EXIT, PsmapCallback.DESAY_TMC,
            PsmapCallback.DESAY_SKIN));

    companion object {
        fun find(descriptor: String?) = entries.firstOrNull { it.descriptor == descriptor }
    }
}
