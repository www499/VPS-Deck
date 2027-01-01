package dev.vpsdeck.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import org.json.JSONObject

@Immutable
data class TerminalPalette(
    val background: String,
    val foreground: String,
    val cursor: String,
    val cursorAccent: String,
    val selectionBackground: String,
    val black: String,
    val red: String,
    val green: String,
    val yellow: String,
    val blue: String,
    val magenta: String,
    val cyan: String,
    val white: String,
    val brightBlack: String,
    val brightRed: String,
    val brightGreen: String,
    val brightYellow: String,
    val brightBlue: String,
    val brightMagenta: String,
    val brightCyan: String,
    val brightWhite: String,
) {
    fun toJson() = JSONObject().apply {
        put("background", background)
        put("foreground", foreground)
        put("cursor", cursor)
        put("cursorAccent", cursorAccent)
        put("selectionBackground", selectionBackground)
        put("black", black)
        put("red", red)
        put("green", green)
        put("yellow", yellow)
        put("blue", blue)
        put("magenta", magenta)
        put("cyan", cyan)
        put("white", white)
        put("brightBlack", brightBlack)
        put("brightRed", brightRed)
        put("brightGreen", brightGreen)
        put("brightYellow", brightYellow)
        put("brightBlue", brightBlue)
        put("brightMagenta", brightMagenta)
        put("brightCyan", brightCyan)
        put("brightWhite", brightWhite)
    }
}

@Immutable
data class DeckPalette(
    val isLight: Boolean,
    val background: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val surfaceSubtle: Color,
    val accent: Color,
    val secondary: Color,
    val success: Color,
    val amber: Color,
    val danger: Color,
    val ink: Color,
    val muted: Color,
    val hair: Color,
    val terminal: TerminalPalette,
) {
    val onAccent = if (isLight) Color.White else surfaceSubtle
    val onSecondary = onAccent
    val onDanger = if (isLight) Color.White else Color.Black
    val accentContainer = tint(accent)
    val secondaryContainer = tint(secondary)
    val mutedText = label(muted)
    val onAccentContainer = label(accent)
    val onSecondaryContainer = label(secondary)
    val outline = muted.copy(alpha = .68f).compositeOver(surface)
    val terminalBackground = terminal.background.asColor()

    fun tint(color: Color) = color.copy(alpha = .16f).compositeOver(surface)

    // Preserve the hue of small labels while increasing contrast on tinted surfaces.
    fun label(color: Color) =
        (if (isLight) Color.Black else ink)
            .copy(alpha = if (isLight) .36f else .42f)
            .compositeOver(color)
}

internal fun String.asColor() = Color(0xff000000L or removePrefix("#").toLong(16))

enum class DeckThemeId(
    val id: String,
    val title: String,
    val subtitle: String,
    private val palette: DeckPalette,
) {
    TOKYO_NIGHT(
        "tokyo_night", "Tokyo Night", "东京夜霓",
        DeckPalette(
            isLight = false,
            background = Color(0xff1A1B26),
            surface = Color(0xff222436),
            surfaceElevated = Color(0xff2A2E45),
            surfaceSubtle = Color(0xff161722),
            accent = Color(0xff7AA2F7),
            secondary = Color(0xffBB9AF7),
            success = Color(0xff73DACA),
            amber = Color(0xffE0AF68),
            danger = Color(0xffF7768E),
            ink = Color(0xffC0CAF5),
            muted = Color(0xff787C99),
            hair = Color(0xff343A57),
            terminal = TerminalPalette(
                "#161722", "#C0CAF5", "#7AA2F7", "#161722", "#33467C",
                "#414868", "#F7768E", "#9ECE6A", "#E0AF68",
                "#7AA2F7", "#BB9AF7", "#7DCFFF", "#A9B1D6",
                "#565F89", "#FF899D", "#B9F27C", "#FFC777",
                "#89B4FA", "#C7A9FF", "#B4F9F8", "#C0CAF5",
            ),
        ),
    ),
    CATPPUCCIN_MOCHA(
        "catppuccin_mocha", "Catppuccin Mocha", "摩卡粉雾",
        DeckPalette(
            isLight = false,
            background = Color(0xff1E1E2E),
            surface = Color(0xff26273B),
            surfaceElevated = Color(0xff313244),
            surfaceSubtle = Color(0xff181825),
            accent = Color(0xffCBA6F7),
            secondary = Color(0xff89B4FA),
            success = Color(0xffA6E3A1),
            amber = Color(0xffF9E2AF),
            danger = Color(0xffF38BA8),
            ink = Color(0xffCDD6F4),
            muted = Color(0xff9399B2),
            hair = Color(0xff45475A),
            terminal = TerminalPalette(
                "#181825", "#CDD6F4", "#F5E0DC", "#181825", "#45475A",
                "#45475A", "#F38BA8", "#A6E3A1", "#F9E2AF",
                "#89B4FA", "#F5C2E7", "#94E2D5", "#BAC2DE",
                "#585B70", "#F5A3B9", "#B5E8AF", "#FBEAC3",
                "#A4C7FC", "#F7D0EC", "#A6EEE3", "#A6ADC8",
            ),
        ),
    ),
    NORD(
        "nord", "Nord", "北欧极夜",
        DeckPalette(
            isLight = false,
            background = Color(0xff242933),
            surface = Color(0xff2E3440),
            surfaceElevated = Color(0xff3B4252),
            surfaceSubtle = Color(0xff1F242D),
            accent = Color(0xff88C0D0),
            secondary = Color(0xff81A1C1),
            success = Color(0xffA3BE8C),
            amber = Color(0xffEBCB8B),
            danger = Color(0xffBF616A),
            ink = Color(0xffECEFF4),
            muted = Color(0xff9AA5B8),
            hair = Color(0xff434C5E),
            terminal = TerminalPalette(
                "#1F242D", "#ECEFF4", "#88C0D0", "#1F242D", "#434C5E",
                "#3B4252", "#BF616A", "#A3BE8C", "#EBCB8B",
                "#81A1C1", "#B48EAD", "#88C0D0", "#E5E9F0",
                "#4C566A", "#D08770", "#B1D19A", "#F2D9A3",
                "#8FBCBB", "#C69FBE", "#8FBCBB", "#ECEFF4",
            ),
        ),
    ),
    ROSE_PINE(
        "rose_pine", "Rosé Pine", "玫瑰松影",
        DeckPalette(
            isLight = false,
            background = Color(0xff191724),
            surface = Color(0xff1F1D2E),
            surfaceElevated = Color(0xff26233A),
            surfaceSubtle = Color(0xff14121E),
            accent = Color(0xffEBBCBA),
            secondary = Color(0xffC4A7E7),
            success = Color(0xff9CCFD8),
            amber = Color(0xffF6C177),
            danger = Color(0xffEB6F92),
            ink = Color(0xffE0DEF4),
            muted = Color(0xff908CAA),
            hair = Color(0xff393552),
            terminal = TerminalPalette(
                "#14121E", "#E0DEF4", "#EBBCBA", "#14121E", "#403D52",
                "#26233A", "#EB6F92", "#9CCFD8", "#F6C177",
                "#31748F", "#C4A7E7", "#EBBCBA", "#E0DEF4",
                "#6E6A86", "#FF87A5", "#ADE5EC", "#FFD398",
                "#69A8C2", "#D8B8FA", "#FFCFCC", "#F3F1FF",
            ),
        ),
    ),
    GRUVBOX_DARK(
        "gruvbox_dark", "Gruvbox", "复古暖棕",
        DeckPalette(
            isLight = false,
            background = Color(0xff1D2021),
            surface = Color(0xff282828),
            surfaceElevated = Color(0xff32302F),
            surfaceSubtle = Color(0xff17191A),
            accent = Color(0xffFE8019),
            secondary = Color(0xff83A598),
            success = Color(0xffB8BB26),
            amber = Color(0xffFABD2F),
            danger = Color(0xffFB4934),
            ink = Color(0xffEBDBB2),
            muted = Color(0xffA89984),
            hair = Color(0xff504945),
            terminal = TerminalPalette(
                "#17191A", "#EBDBB2", "#FE8019", "#17191A", "#504945",
                "#282828", "#CC241D", "#98971A", "#D79921",
                "#458588", "#B16286", "#689D6A", "#A89984",
                "#928374", "#FB4934", "#B8BB26", "#FABD2F",
                "#83A598", "#D3869B", "#8EC07C", "#EBDBB2",
            ),
        ),
    ),
    DECK_CLASSIC(
        "deck_classic", "经典青墨", "原版深邃",
        DeckPalette(
            isLight = false,
            background = Color(0xff0C1115),
            surface = Color(0xff151D23),
            surfaceElevated = Color(0xff1C2931),
            surfaceSubtle = Color(0xff080D11),
            accent = Color(0xff81D9CF),
            secondary = Color(0xff86C1EE),
            success = Color(0xff81D9CF),
            amber = Color(0xffE9BD77),
            danger = Color(0xffFF9295),
            ink = Color(0xffE5EEF2),
            muted = Color(0xff9BAEB7),
            hair = Color(0xff29353D),
            terminal = TerminalPalette(
                "#080D11", "#D9E5EB", "#83DFD2", "#080D11", "#325466",
                "#141B20", "#EF8284", "#96D6A3", "#ECC37A",
                "#77BFF6", "#CAABF0", "#72D3D1", "#DCE5ED",
                "#798993", "#FF9997", "#ACE7A5", "#FFD791",
                "#91C9FB", "#D3B7FF", "#8BE8DE", "#FFFFFF",
            ),
        ),
    ),
    CATPPUCCIN_LATTE(
        "catppuccin_latte", "Catppuccin Latte", "拿铁晴光",
        DeckPalette(
            isLight = true,
            background = Color(0xffEFF1F5),
            surface = Color(0xffFFFFFF),
            surfaceElevated = Color(0xffE6E9EF),
            surfaceSubtle = Color(0xffE0E4EC),
            accent = Color(0xff1E66F5),
            secondary = Color(0xff8839EF),
            success = Color(0xff40A02B),
            amber = Color(0xffDF8E1D),
            danger = Color(0xffD20F39),
            ink = Color(0xff4C4F69),
            muted = Color(0xff5C5F77),
            hair = Color(0xffCCD0DA),
            terminal = TerminalPalette(
                "#EFF1F5", "#4C4F69", "#1E66F5", "#FFFFFF", "#BCCFF9",
                "#5C5F77", "#D20F39", "#287B21", "#A35E06",
                "#1E66F5", "#8839EF", "#087B88", "#ACB0BE",
                "#6C6F85", "#C21645", "#338623", "#AF680C",
                "#245BD3", "#7934CF", "#087A97", "#CCD0DA",
            ),
        ),
    );

    fun resolve(oled: Boolean): DeckPalette {
        if (!oled || palette.isLight) return palette
        fun dim(color: Color) = color.copy(alpha = .52f).compositeOver(Color.Black)
        return palette.copy(
            background = Color.Black,
            surface = dim(palette.surface),
            surfaceElevated = dim(palette.surfaceElevated),
            surfaceSubtle = dim(palette.surfaceSubtle),
            terminal = palette.terminal.copy(background = "#000000"),
        )
    }

    companion object {
        fun fromId(id: String?) = entries.firstOrNull { it.id == id } ?: TOKYO_NIGHT
    }
}

val LocalDeckColors = staticCompositionLocalOf { DeckThemeId.TOKYO_NIGHT.resolve(false) }

val DeckColors: DeckPalette
    @Composable @ReadOnlyComposable get() = LocalDeckColors.current

internal fun DeckPalette.scheme(): ColorScheme {
    val base = if (isLight) lightColorScheme() else darkColorScheme()
    return base.copy(
        primary = accent,
        onPrimary = onAccent,
        primaryContainer = accentContainer,
        onPrimaryContainer = onAccentContainer,
        inversePrimary = if (isLight) accentContainer else surfaceSubtle,
        secondary = secondary,
        onSecondary = onSecondary,
        secondaryContainer = secondaryContainer,
        onSecondaryContainer = onSecondaryContainer,
        tertiary = success,
        onTertiary = if (isLight) Color.Black else surfaceSubtle,
        tertiaryContainer = tint(success),
        onTertiaryContainer = label(success),
        background = background,
        onBackground = ink,
        surface = surface,
        onSurface = ink,
        surfaceVariant = surfaceElevated,
        onSurfaceVariant = mutedText,
        surfaceTint = accent,
        inverseSurface = ink,
        inverseOnSurface = background,
        error = danger,
        onError = onDanger,
        errorContainer = tint(danger),
        onErrorContainer = label(danger),
        outline = outline,
        outlineVariant = hair,
        scrim = Color.Black,
        surfaceBright = if (isLight) surface else surfaceElevated,
        surfaceDim = if (isLight) surfaceSubtle else background,
        surfaceContainerLowest = if (isLight) surface else surfaceSubtle,
        surfaceContainerLow = if (isLight) background else surface,
        surfaceContainer = surface,
        surfaceContainerHigh = surfaceElevated,
        surfaceContainerHighest = hair.copy(alpha = .42f).compositeOver(surfaceElevated),
    )
}

private tailrec fun Context.activity(): Activity? =
    when {
        this is Activity -> this
        this is ContextWrapper && baseContext !== this -> baseContext?.activity()
        else -> null
    }

@Composable
fun DeckTheme(themeId: DeckThemeId, oled: Boolean, body: @Composable () -> Unit) {
    val palette = remember(themeId, oled) { themeId.resolve(oled) }
    val scheme = remember(palette) { palette.scheme() }
    val view = LocalView.current
    if (!LocalInspectionMode.current) {
        SideEffect {
            val window = view.context.activity()?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = palette.isLight
                isAppearanceLightNavigationBars = palette.isLight
            }
        }
    }
    CompositionLocalProvider(LocalDeckColors provides palette) {
        MaterialTheme(
            colorScheme = scheme,
            shapes = Shapes(
                small = RoundedCornerShape(10.dp),
                medium = RoundedCornerShape(12.dp),
                large = Curve,
                extraLarge = RoundedCornerShape(22.dp),
            ),
            content = body,
        )
    }
}
