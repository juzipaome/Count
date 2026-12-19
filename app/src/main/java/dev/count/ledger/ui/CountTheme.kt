package dev.count.ledger.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

internal enum class ThemeColorMode(val label: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色"),
}

internal data class ThemePreference(
    val colorMode: ThemeColorMode = ThemeColorMode.SYSTEM,
    val monetEnabled: Boolean = false,
) {
    fun resolveColorSchemeMode(supportsMonet: Boolean): ColorSchemeMode {
        val useMonet = monetEnabled && supportsMonet
        return when (colorMode) {
            ThemeColorMode.SYSTEM -> if (useMonet) ColorSchemeMode.MonetSystem else ColorSchemeMode.System
            ThemeColorMode.LIGHT -> if (useMonet) ColorSchemeMode.MonetLight else ColorSchemeMode.Light
            ThemeColorMode.DARK -> if (useMonet) ColorSchemeMode.MonetDark else ColorSchemeMode.Dark
        }
    }

    fun isDark(systemDark: Boolean): Boolean = when (colorMode) {
        ThemeColorMode.SYSTEM -> systemDark
        ThemeColorMode.LIGHT -> false
        ThemeColorMode.DARK -> true
    }
}

internal class ThemePrefs internal constructor(
    private val prefs: SharedPreferences,
) {
    private constructor(context: Context) : this(
        (context.applicationContext ?: context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    )

    private val lock = Any()
    private val _preference = MutableStateFlow(readLocked())
    val preference: StateFlow<ThemePreference> = _preference.asStateFlow()

    fun setColorMode(mode: ThemeColorMode) {
        synchronized(lock) {
            val next = _preference.value.copy(colorMode = mode)
            if (next != _preference.value) {
                prefs.edit { putString(KEY_COLOR_MODE, mode.name) }
                _preference.value = next
            }
        }
    }

    fun setMonetEnabled(enabled: Boolean) {
        synchronized(lock) {
            val next = _preference.value.copy(monetEnabled = enabled)
            if (next != _preference.value) {
                prefs.edit { putBoolean(KEY_MONET_ENABLED, enabled) }
                _preference.value = next
            }
        }
    }

    fun update(colorMode: ThemeColorMode, monetEnabled: Boolean) {
        synchronized(lock) {
            val next = ThemePreference(colorMode = colorMode, monetEnabled = monetEnabled)
            if (next != _preference.value) {
                prefs.edit {
                    putString(KEY_COLOR_MODE, colorMode.name)
                    putBoolean(KEY_MONET_ENABLED, monetEnabled)
                }
                _preference.value = next
            }
        }
    }

    private fun readLocked(): ThemePreference {
        val rawMode = prefs.getString(KEY_COLOR_MODE, null)
        val colorMode = ThemeColorMode.entries.firstOrNull { it.name == rawMode } ?: ThemeColorMode.SYSTEM
        val monetEnabled = prefs.getBoolean(KEY_MONET_ENABLED, false)
        return ThemePreference(colorMode = colorMode, monetEnabled = monetEnabled)
    }

    companion object {
        private const val PREFS_NAME = "count_ui_prefs"
        private const val KEY_COLOR_MODE = "theme_color_mode"
        private const val KEY_MONET_ENABLED = "theme_monet_enabled"
        private val instanceLock = Any()

        @Volatile
        private var sharedInstance: ThemePrefs? = null

        fun shared(context: Context): ThemePrefs {
            val existing = sharedInstance
            if (existing != null) return existing
            return synchronized(instanceLock) {
                sharedInstance ?: ThemePrefs(context).also { sharedInstance = it }
            }
        }
    }
}

internal val LocalCountDarkTheme = staticCompositionLocalOf { false }

@Composable
internal fun CountTheme(content: @Composable () -> Unit) {
    // Adapted from Miuix v0.9.5-rc04 ui/Theme.kt. Apache-2.0, compose-miuix-ui contributors.
    val context = LocalContext.current
    val themePrefs = remember(context) { ThemePrefs.shared(context) }
    val themePreference by themePrefs.preference.collectAsStateWithLifecycle()
    val systemDark = isSystemInDarkTheme()
    val supportsMonet = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val colorSchemeMode = themePreference.resolveColorSchemeMode(supportsMonet = supportsMonet)
    val effectiveDark = themePreference.isDark(systemDark)
    val controller = remember(colorSchemeMode) {
        ThemeController(colorSchemeMode = colorSchemeMode)
    }
    val backdrop = rememberCountBackdrop()
    val topLayer = remember { TopLayerState() }
    MiuixTheme(controller = controller) {
        CompositionLocalProvider(
            LocalCountDarkTheme provides effectiveDark,
            LocalCountBackdrop provides backdrop,
            LocalTopLayer provides topLayer,
        ) {
            Box(Modifier.fillMaxSize()) {
                content()
                TopLayerHost(topLayer)
            }
        }
    }
}

private val LightSharePalette = listOf(
    Color(0xFF3482FF), // Miuix blue
    Color(0xFF19A47B), // Emerald teal
    Color(0xFFD97714), // Warm amber
    Color(0xFFE85568), // Coral rose
    Color(0xFF7864EC), // Soft violet
    Color(0xFF087C94), // Deep cyan
    Color(0xFF7C8594), // Neutral slate for OTHER
)

private val DarkSharePalette = listOf(
    Color(0xFF5A9CFF), // Miuix blue
    Color(0xFF3ECF9E), // Mint teal
    Color(0xFFF7B046), // Warm amber
    Color(0xFFF47A86), // Coral rose
    Color(0xFF9B8CFF), // Soft violet
    Color(0xFF38BFD6), // Bright cyan
    Color(0xFF8E96A4), // Neutral slate for OTHER
)

private val MiuixDefaultLightPrimary = Color(0xFF3482FF)
private val MiuixDefaultDarkPrimary = Color(0xFF277AF7)

/**
 * Multi-hue categorical donut chart palette (6 distinct category colors + 1 trailing neutral
 * slate gray for the OTHER slice). Every swatch preserves >= 3.0:1 contrast against Miuix Card
 * surfaces (#FFFFFF Light / #242424 Dark).
 */
internal fun sharePaletteColors(
    dark: Boolean,
    @Suppress("UNUSED_PARAMETER") primary: Color = if (dark) MiuixDefaultDarkPrimary else MiuixDefaultLightPrimary,
): List<Color> = if (dark) DarkSharePalette else LightSharePalette

@Composable
internal fun rememberSharePalette(): List<Color> {
    val dark = LocalCountDarkTheme.current
    return remember(dark) { sharePaletteColors(dark = dark) }
}

/** Semantic income red meeting >= 4.5:1 contrast against both card and surface colors. */
internal fun countIncomeColor(dark: Boolean): Color =
    if (dark) Color(0xFFF27D6D) else Color(0xFFC9352B)

/** Semantic expense green meeting >= 4.5:1 contrast against both card and surface colors. */
internal fun countExpenseColor(dark: Boolean): Color =
    if (dark) Color(0xFF47C48E) else Color(0xFF147D4E)

@Composable
internal fun rememberIncomeColor(): Color {
    val dark = LocalCountDarkTheme.current
    return remember(dark) { countIncomeColor(dark) }
}

@Composable
internal fun rememberExpenseColor(): Color {
    val dark = LocalCountDarkTheme.current
    return remember(dark) { countExpenseColor(dark) }
}
