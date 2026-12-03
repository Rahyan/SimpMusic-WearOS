package com.maxrave.simpmusic.companion

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.RequiresApi

internal enum class CompanionIcon(val palette: String, val alias: String) {
    ORIGINAL("original", "Original"), OCEAN("ocean", "Ocean"), FOREST("forest", "Forest"),
    SUNSET("sunset", "Sunset"), ORCHID("orchid", "Orchid"), MONO("mono", "Mono"),
    WALLPAPER("wallpaper", "Wallpaper");

    companion object {
        fun forPalette(value: String?) = entries.firstOrNull { it.palette == value } ?: ORIGINAL
    }
}

internal data class LauncherIconChange(val icon: CompanionIcon, val enabled: Boolean)

/** Enable the replacement first on older Android versions, so the app never loses its launcher. */
internal fun launcherIconChanges(target: CompanionIcon, active: Set<CompanionIcon>): List<LauncherIconChange> = buildList {
    if (target !in active) add(LauncherIconChange(target, true))
    active.filter { it != target }.forEach { add(LauncherIconChange(it, false)) }
}

/** Only aliases are changed. Explicit activity, sharing, deep links and Wear launch targets stay enabled. */
internal object CompanionLauncherIcons {
    private const val ALIAS_PREFIX = "com.maxrave.simpmusic.companion.launcher."

    @Synchronized
    fun apply(context: Context, palette: String): Boolean {
        val manager = context.packageManager
        fun component(icon: CompanionIcon) = ComponentName(context.packageName, ALIAS_PREFIX + icon.alias)
        fun isEnabled(icon: CompanionIcon) = when (manager.getComponentEnabledSetting(component(icon))) {
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> icon == CompanionIcon.ORIGINAL
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            else -> false
        }
        return try {
            val active = CompanionIcon.entries.filter(::isEnabled).toSet()
            val changes = launcherIconChanges(CompanionIcon.forPalette(palette), active)
            if (changes.isEmpty()) return true
            if (Build.VERSION.SDK_INT >= 33) {
                Api33.apply(manager, changes.map { component(it.icon) to it.enabled })
            } else {
                try {
                    changes.forEach { change -> manager.setComponentEnabledSetting(component(change.icon),
                        if (change.enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP) }
                } catch (error: Exception) {
                    // Keep a usable single entry if an older launcher/package manager rejects a partial switch.
                    val fallback = active.firstOrNull() ?: CompanionIcon.ORIGINAL
                    runCatching {
                        manager.setComponentEnabledSetting(component(fallback), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
                        CompanionIcon.entries.filter { it != fallback && isEnabled(it) }.forEach { icon ->
                            manager.setComponentEnabledSetting(component(icon), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
                        }
                    }
                    throw error
                }
            }
            true
        } catch (_: Exception) {
            com.maxrave.logger.Logger.w("LauncherIcon", "Couldn’t update the companion launcher icon. It will retry when the app opens.")
            false
        }
    }

    @RequiresApi(33)
    private object Api33 {
        fun apply(manager: PackageManager, changes: List<Pair<ComponentName, Boolean>>) {
            manager.setComponentEnabledSettings(changes.map { (component, enabled) ->
                PackageManager.ComponentEnabledSetting(component,
                    if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP)
            })
        }
    }
}
