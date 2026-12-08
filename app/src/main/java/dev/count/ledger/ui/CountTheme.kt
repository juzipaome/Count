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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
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

private val LightDonutLuminances = listOf(0.032f, 0.072f, 0.128f, 0.198f, 0.278f)
private val DarkDonutLuminances = listOf(0.760f, 0.560f, 0.390f, 0.265f, 0.175f)
private val LightOtherColor = Color(0xFF6E7785)
private val DarkOtherColor = Color(0xFF8E96A4)
private val MiuixDefaultLightPrimary = Color(0xFF3482FF)
private val MiuixDefaultDarkPrimary = Color(0xFF277AF7)

private fun colorAtLuminance(primary: Color, targetLuminance: Float): Color {
    val clamped = targetLuminance.coerceIn(0f, 1f)
    val primaryLum = primary.luminance()
    if (primaryLum <= 0.001f || primaryLum >= 0.999f) {
        return lerp(Color.Black, Color.White, clamped)
    }
    val (lowColor, highColor) = if (clamped <= primaryLum) {
        Color.Black to primary
    } else {
        primary to Color.White
    }
    var low = 0f
    var high = 1f
    repeat(18) {
        val mid = (low + high) * 0.5f
        val candidate = lerp(lowColor, highColor, mid)
        if (candidate.luminance() < clamped) low = mid else high = mid
    }
    return lerp(lowColor, highColor, (low + high) * 0.5f)
}

/**
 * Donut chart palette derived from the active Miuix primary color plus one neutral slate gray
 * for the trailing/OTHER slice. Every color preserves >= 3.0:1 contrast against Miuix Card
 * surfaces (#FFFFFF Light / #242424 Dark) and steps luminance monotonically across primary slices.
 */
internal fun sharePaletteColors(
    dark: Boolean,
    primary: Color = if (dark) MiuixDefaultDarkPrimary else MiuixDefaultLightPrimary,
): List<Color> {
    val targets = if (dark) DarkDonutLuminances else LightDonutLuminances
    val other = if (dark) DarkOtherColor else LightOtherColor
    return targets.map { target -> colorAtLuminance(primary, target) } + other
}

@Composable
internal fun rememberSharePalette(): List<Color> {
    val primary = MiuixTheme.colorScheme.primary
    val dark = LocalCountDarkTheme.current
    return remember(primary, dark) { sharePaletteColors(dark = dark, primary = primary) }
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
