package fr.mirdyne.ondelle.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/**
 * Palette Ondelle : bleu profond / turquoise, sans référence à une marque tierce.
 *
 * Les paires premier plan / arrière-plan sont choisies pour garder un contraste
 * lisible en extérieur (texte principal sur fond, libellés de boutons pleins).
 * La couleur dynamique est désactivée par défaut afin que les états
 * (erreur, réponse simulée, consentements) gardent des couleurs prévisibles.
 */

// --- Clair ---
private val PrimaryLight = Color(0xFF005C63)
private val OnPrimaryLight = Color(0xFFFFFFFF)
private val PrimaryContainerLight = Color(0xFF9EF1F5)
private val OnPrimaryContainerLight = Color(0xFF002022)
private val SecondaryLight = Color(0xFF4A6267)
private val OnSecondaryLight = Color(0xFFFFFFFF)
private val SecondaryContainerLight = Color(0xFFCCE7EC)
private val OnSecondaryContainerLight = Color(0xFF051F23)
private val TertiaryLight = Color(0xFF535E7E)
private val OnTertiaryLight = Color(0xFFFFFFFF)
private val TertiaryContainerLight = Color(0xFFDAE2FF)
private val OnTertiaryContainerLight = Color(0xFF0E1A37)
private val ErrorLight = Color(0xFFBA1A1A)
private val OnErrorLight = Color(0xFFFFFFFF)
private val ErrorContainerLight = Color(0xFFFFDAD6)
private val OnErrorContainerLight = Color(0xFF410002)
private val BackgroundLight = Color(0xFFF4FAFB)
private val OnBackgroundLight = Color(0xFF161D1E)
private val SurfaceLight = Color(0xFFF4FAFB)
private val OnSurfaceLight = Color(0xFF161D1E)
private val SurfaceVariantLight = Color(0xFFDAE4E6)
private val OnSurfaceVariantLight = Color(0xFF3F484A)
private val OutlineLight = Color(0xFF6F797A)

// --- Sombre ---
private val PrimaryDark = Color(0xFF82D3D9)
private val OnPrimaryDark = Color(0xFF00363A)
private val PrimaryContainerDark = Color(0xFF004F54)
private val OnPrimaryContainerDark = Color(0xFF9EF1F5)
private val SecondaryDark = Color(0xFFB0CBD0)
private val OnSecondaryDark = Color(0xFF1B3438)
private val SecondaryContainerDark = Color(0xFF324B4F)
private val OnSecondaryContainerDark = Color(0xFFCCE7EC)
private val TertiaryDark = Color(0xFFBBC6EA)
private val OnTertiaryDark = Color(0xFF24304E)
private val TertiaryContainerDark = Color(0xFF3B4665)
private val OnTertiaryContainerDark = Color(0xFFDAE2FF)
private val ErrorDark = Color(0xFFFFB4AB)
private val OnErrorDark = Color(0xFF690005)
private val ErrorContainerDark = Color(0xFF93000A)
private val OnErrorContainerDark = Color(0xFFFFDAD6)
private val BackgroundDark = Color(0xFF0E1516)
private val OnBackgroundDark = Color(0xFFDEE3E4)
private val SurfaceDark = Color(0xFF0E1516)
private val OnSurfaceDark = Color(0xFFDEE3E4)
private val SurfaceVariantDark = Color(0xFF3F484A)
private val OnSurfaceVariantDark = Color(0xFFBFC8CA)
private val OutlineDark = Color(0xFF899294)

private val OndelleLightColorScheme = lightColorScheme(
    primary = PrimaryLight,
    onPrimary = OnPrimaryLight,
    primaryContainer = PrimaryContainerLight,
    onPrimaryContainer = OnPrimaryContainerLight,
    secondary = SecondaryLight,
    onSecondary = OnSecondaryLight,
    secondaryContainer = SecondaryContainerLight,
    onSecondaryContainer = OnSecondaryContainerLight,
    tertiary = TertiaryLight,
    onTertiary = OnTertiaryLight,
    tertiaryContainer = TertiaryContainerLight,
    onTertiaryContainer = OnTertiaryContainerLight,
    error = ErrorLight,
    onError = OnErrorLight,
    errorContainer = ErrorContainerLight,
    onErrorContainer = OnErrorContainerLight,
    background = BackgroundLight,
    onBackground = OnBackgroundLight,
    surface = SurfaceLight,
    onSurface = OnSurfaceLight,
    surfaceVariant = SurfaceVariantLight,
    onSurfaceVariant = OnSurfaceVariantLight,
    outline = OutlineLight,
)

private val OndelleDarkColorScheme = darkColorScheme(
    primary = PrimaryDark,
    onPrimary = OnPrimaryDark,
    primaryContainer = PrimaryContainerDark,
    onPrimaryContainer = OnPrimaryContainerDark,
    secondary = SecondaryDark,
    onSecondary = OnSecondaryDark,
    secondaryContainer = SecondaryContainerDark,
    onSecondaryContainer = OnSecondaryContainerDark,
    tertiary = TertiaryDark,
    onTertiary = OnTertiaryDark,
    tertiaryContainer = TertiaryContainerDark,
    onTertiaryContainer = OnTertiaryContainerDark,
    error = ErrorDark,
    onError = OnErrorDark,
    errorContainer = ErrorContainerDark,
    onErrorContainer = OnErrorContainerDark,
    background = BackgroundDark,
    onBackground = OnBackgroundDark,
    surface = SurfaceDark,
    onSurface = OnSurfaceDark,
    surfaceVariant = SurfaceVariantDark,
    onSurfaceVariant = OnSurfaceVariantDark,
    outline = OutlineDark,
)

/** Coins arrondis généreux : cibles visuelles nettes, lisibles d'une main. */
private val OndelleShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

/**
 * Thème Material 3 d'Ondelle.
 *
 * @param darkTheme suit le réglage système par défaut.
 * @param dynamicColor couleur dynamique Android 12+ ; désactivée par défaut
 *   pour conserver des couleurs d'état prévisibles et contrastées.
 */
@Composable
fun OndelleTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> OndelleDarkColorScheme
        else -> OndelleLightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography(),
        shapes = OndelleShapes,
        content = content,
    )
}
