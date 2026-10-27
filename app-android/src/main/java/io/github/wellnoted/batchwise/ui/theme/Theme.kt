package io.github.wellnoted.batchwise.ui.theme

import android.app.Activity
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CardColors
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CardElevation
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import io.github.wellnoted.batchwise.container
import io.github.wellnoted.batchwise.data.DisplaySettings
import io.github.wellnoted.batchwise.data.ThemeMode

internal val BrandLight = lightColorScheme(
    primary = Green40,
    onPrimary = SurfaceLight,
    primaryContainer = Green90,
    onPrimaryContainer = Green10,
    secondary = Sage40,
    secondaryContainer = Sage90,
    tertiary = Citrus40,
    tertiaryContainer = Citrus90,
    background = SurfaceLight,
    surface = SurfaceLight,
    onBackground = OnSurfaceLight,
    onSurface = OnSurfaceLight,
)

internal val BrandDark = darkColorScheme(
    primary = Green80,
    onPrimary = Green10,
    primaryContainer = Green30,
    onPrimaryContainer = Green90,
    secondary = Sage80,
    secondaryContainer = Sage30,
    tertiary = Citrus80,
    onTertiary = Citrus20,
    background = SurfaceDark,
    surface = SurfaceDark,
    onBackground = OnSurfaceDark,
    onSurface = OnSurfaceDark,
)

private val BatchWiseShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

private val Base = Typography()

private val BatchWiseTypography = Typography(
    headlineLarge = Base.headlineLarge.copy(fontWeight = FontWeight.SemiBold),
    titleLarge = Base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
)

/** Every style a step heavier: regular text becomes semi-bold, titles bold. */
internal fun Typography.bolder(): Typography {
    fun TextStyle.b() = copy(fontWeight = if ((fontWeight ?: FontWeight.Normal) >= FontWeight.Medium) FontWeight.Bold else FontWeight.SemiBold)
    return copy(
        displayLarge = displayLarge.b(), displayMedium = displayMedium.b(), displaySmall = displaySmall.b(),
        headlineLarge = headlineLarge.b(), headlineMedium = headlineMedium.b(), headlineSmall = headlineSmall.b(),
        titleLarge = titleLarge.b(), titleMedium = titleMedium.b(), titleSmall = titleSmall.b(),
        bodyLarge = bodyLarge.b(), bodyMedium = bodyMedium.b(), bodySmall = bodySmall.b(),
        labelLarge = labelLarge.b(), labelMedium = labelMedium.b(), labelSmall = labelSmall.b(),
    )
}

/** This phone's display settings, for the few places that draw differently with them (outlined cards). */
val LocalDisplay = staticCompositionLocalOf { DisplaySettings() }

/** App theme, with this phone's appearance and accessibility settings. */
@Composable
fun BatchWiseTheme(content: @Composable () -> Unit) {
    val settings by LocalContext.current.container.display.settings.collectAsState()
    BatchWiseTheme(settings, content = content)
}

/**
 * The theme for [settings]: light or dark, the accent's colours, high
 * contrast and hand-set colours ([Schemes.build]); text scaled on top of the
 * phone's own font size and made bolder if asked; bigger tap areas.
 */
@Composable
fun BatchWiseTheme(
    settings: DisplaySettings,
    systemDark: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val dark = when (settings.theme) {
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    val wallpaper = remember(dark, context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else null
    }
    val colors = remember(settings, dark, wallpaper) { Schemes.build(settings, dark, wallpaper) }
    val typography = remember(settings.boldText) { if (settings.boldText) BatchWiseTypography.bolder() else BatchWiseTypography }

    // Status and navigation bar icons follow the app's theme, not the phone's.
    val view = LocalView.current
    if (!view.isInEditMode) SideEffect {
        var c = view.context
        while (c is ContextWrapper && c !is Activity) c = c.baseContext
        (c as? Activity)?.window?.let { w ->
            WindowCompat.getInsetsController(w, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    Motion.reduced = settings.reduceMotion

    val density = LocalDensity.current
    CompositionLocalProvider(
        LocalDisplay provides settings,
        LocalDensity provides Density(density.density, density.fontScale * settings.textScale),
        LocalMinimumInteractiveComponentSize provides if (settings.largeTargets) 56.dp else 48.dp,
    ) {
        MaterialTheme(
            colorScheme = colors,
            shapes = BatchWiseShapes,
            typography = typography,
            content = content,
        )
    }
}

/**
 * Whether animations should finish at once. The theme sets it; the activity's
 * recomposer reads it for every animation ([MainActivity]'s motion scale).
 */
object Motion {
    @Volatile var reduced: Boolean = false
}

/** The outline cards get with high contrast on, or [given] when the card sets its own. */
@Composable
fun cardBorder(given: BorderStroke? = null): BorderStroke? =
    given ?: if (LocalDisplay.current.highContrast) BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline) else null

/** Material's card, outlined when high contrast is on. Screens import this one instead of material3's. */
@Composable
fun Card(
    modifier: Modifier = Modifier,
    shape: Shape = CardDefaults.shape,
    colors: CardColors = CardDefaults.cardColors(),
    elevation: CardElevation = CardDefaults.cardElevation(),
    border: BorderStroke? = null,
    content: @Composable ColumnScope.() -> Unit,
) = androidx.compose.material3.Card(modifier, shape, colors, elevation, cardBorder(border), content)

/** The clickable form of [Card]. */
@Composable
fun Card(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = CardDefaults.shape,
    colors: CardColors = CardDefaults.cardColors(),
    elevation: CardElevation = CardDefaults.cardElevation(),
    border: BorderStroke? = null,
    content: @Composable ColumnScope.() -> Unit,
) = androidx.compose.material3.Card(onClick, modifier, enabled, shape, colors, elevation, cardBorder(border), content = content)
