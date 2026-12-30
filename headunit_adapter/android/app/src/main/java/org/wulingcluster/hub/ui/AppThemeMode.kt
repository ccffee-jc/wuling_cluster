package org.wulingcluster.hub.ui

internal enum class AppThemeMode(val key: String, val label: String) {
    SYSTEM("system", "跟随系统"),
    DAY("day", "白天"),
    NIGHT("night", "黑夜");

    fun isDark(systemDark: Boolean): Boolean = when (this) {
        SYSTEM -> systemDark
        DAY -> false
        NIGHT -> true
    }

    companion object {
        const val DISPLAY_PREFS = "studio_display"
        const val PREFERENCE_KEY = "app_theme_mode"

        fun fromKey(key: String?): AppThemeMode = entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}
