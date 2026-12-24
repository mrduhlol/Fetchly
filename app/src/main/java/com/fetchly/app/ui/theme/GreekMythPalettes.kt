package com.fetchly.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/** Selectable Greek mythology palettes compatible with Apollo Marble Theatre. */
enum class MythPalette(
    val displayName: String,
    val subtitle: String,
) {
    APOLLO("Apollo Marble", "Ivory marble, plum & warm brass"),
    POSEIDON("Poseidon Marine", "Deep Aegean blue & aged brass"),
    NYX("Nyx Celestial", "Midnight indigo & starlight silver"),
    HEPHAESTUS("Hephaestus Bronze", "Volcanic charcoal & hammered bronze");

    companion object {
        fun fromName(name: String?): MythPalette =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: APOLLO
    }
}

/** Primary action button tokens matching ApolloTheatre's action surface styling. */
data class MythActionTokens(
    val fill: Color,
    val ink: Color,
    val edge: Color,
)

// Poseidon Marine: deep Aegean blue + aged brass
private val AegeanDeep = Color(0xFF0A2239)
private val AegeanFoam = Color(0xFFF0F6FA)
private val AegeanBrass = Color(0xFFC8A055)

fun poseidonMarineColors(dark: Boolean): ColorScheme {
    val canvas = if (dark) Color(0xFF091827) else AegeanFoam
    val stone = if (dark) Color(0xFF10263B) else Color(0xFFE1EDF5)
    val ink = if (dark) AegeanFoam else AegeanDeep
    val brass = if (dark) Color(0xFFD9B670) else Color(0xFF8C6828)
    val accent = if (dark) Color(0xFF7CC6F2) else Color(0xFF10486E)
    val raised = if (dark) Color(0xFF183652) else Color(0xFFD2E4F0)
    val selection = if (dark) Color(0xFF214A6E) else Color(0xFFC5DCEB)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        background = canvas,
        onBackground = ink,
        surface = stone,
        onSurface = ink,
        surfaceTint = accent,
        surfaceVariant = raised,
        surfaceDim = canvas,
        surfaceBright = stone,
        surfaceContainerLowest = canvas,
        surfaceContainerLow = stone,
        surfaceContainer = stone,
        surfaceContainerHigh = raised,
        surfaceContainerHighest = selection,
        onSurfaceVariant = if (dark) Color(0xFFB9D2E3) else Color(0xFF3E596E),
        primary = accent,
        onPrimary = if (dark) AegeanDeep else AegeanFoam,
        primaryContainer = selection,
        onPrimaryContainer = ink,
        secondary = ink,
        onSecondary = canvas,
        secondaryContainer = selection,
        onSecondaryContainer = ink,
        tertiary = brass,
        onTertiary = if (dark) AegeanDeep else AegeanFoam,
        tertiaryContainer = raised,
        onTertiaryContainer = ink,
        inverseSurface = ink,
        inverseOnSurface = canvas,
        inversePrimary = if (dark) Color(0xFF10486E) else Color(0xFF7CC6F2),
        outline = brass,
        outlineVariant = brass.copy(alpha = 0.45f),
    )
}

// Nyx Celestial: midnight indigo + starlight silver
private val NyxIndigo = Color(0xFF171433)
private val NyxStarlight = Color(0xFFF3F4FA)
private val NyxSilver = Color(0xFFB8C0D9)

fun nyxCelestialColors(dark: Boolean): ColorScheme {
    val canvas = if (dark) Color(0xFF0E0D20) else NyxStarlight
    val stone = if (dark) Color(0xFF191736) else Color(0xFFE7E8F5)
    val ink = if (dark) NyxStarlight else NyxIndigo
    val silver = if (dark) NyxSilver else Color(0xFF5D6687)
    val accent = if (dark) Color(0xFFC4B8FF) else Color(0xFF332A7A)
    val raised = if (dark) Color(0xFF24214A) else Color(0xFFDADCF0)
    val selection = if (dark) Color(0xFF312D61) else Color(0xFFCFD1EB)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        background = canvas,
        onBackground = ink,
        surface = stone,
        onSurface = ink,
        surfaceTint = accent,
        surfaceVariant = raised,
        surfaceDim = canvas,
        surfaceBright = stone,
        surfaceContainerLowest = canvas,
        surfaceContainerLow = stone,
        surfaceContainer = stone,
        surfaceContainerHigh = raised,
        surfaceContainerHighest = selection,
        onSurfaceVariant = if (dark) Color(0xFFC8C9E0) else Color(0xFF4B4D6B),
        primary = accent,
        onPrimary = if (dark) NyxIndigo else NyxStarlight,
        primaryContainer = selection,
        onPrimaryContainer = ink,
        secondary = ink,
        onSecondary = canvas,
        secondaryContainer = selection,
        onSecondaryContainer = ink,
        tertiary = silver,
        onTertiary = if (dark) NyxIndigo else NyxStarlight,
        tertiaryContainer = raised,
        onTertiaryContainer = ink,
        inverseSurface = ink,
        inverseOnSurface = canvas,
        inversePrimary = if (dark) Color(0xFF332A7A) else Color(0xFFC4B8FF),
        outline = silver,
        outlineVariant = silver.copy(alpha = 0.45f),
    )
}

// Hephaestus Bronze: volcanic charcoal + hammered bronze
private val ForgeCharcoal = Color(0xFF231D1A)
private val ForgeAsh = Color(0xFFF7F2ED)
private val ForgeBronze = Color(0xFFCD7F32)

fun hephaestusBronzeColors(dark: Boolean): ColorScheme {
    val canvas = if (dark) Color(0xFF171311) else ForgeAsh
    val stone = if (dark) Color(0xFF241E1B) else Color(0xFFEDE4DC)
    val ink = if (dark) ForgeAsh else ForgeCharcoal
    val bronze = if (dark) Color(0xFFE09A56) else Color(0xFF9A591E)
    val accent = if (dark) Color(0xFFFFB673) else Color(0xFF8C4614)
    val raised = if (dark) Color(0xFF332A26) else Color(0xFFE2D5C9)
    val selection = if (dark) Color(0xFF47372F) else Color(0xFFD9C6B6)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        background = canvas,
        onBackground = ink,
        surface = stone,
        onSurface = ink,
        surfaceTint = accent,
        surfaceVariant = raised,
        surfaceDim = canvas,
        surfaceBright = stone,
        surfaceContainerLowest = canvas,
        surfaceContainerLow = stone,
        surfaceContainer = stone,
        surfaceContainerHigh = raised,
        surfaceContainerHighest = selection,
        onSurfaceVariant = if (dark) Color(0xFFD9C8BE) else Color(0xFF5C4B42),
        primary = accent,
        onPrimary = if (dark) ForgeCharcoal else ForgeAsh,
        primaryContainer = selection,
        onPrimaryContainer = ink,
        secondary = ink,
        onSecondary = canvas,
        secondaryContainer = selection,
        onSecondaryContainer = ink,
        tertiary = bronze,
        onTertiary = if (dark) ForgeCharcoal else ForgeAsh,
        tertiaryContainer = raised,
        onTertiaryContainer = ink,
        inverseSurface = ink,
        inverseOnSurface = canvas,
        inversePrimary = if (dark) Color(0xFF8C4614) else Color(0xFFFFB673),
        outline = bronze,
        outlineVariant = bronze.copy(alpha = 0.45f),
    )
}

fun mythPaletteColors(palette: MythPalette, dark: Boolean): ColorScheme = when (palette) {
    MythPalette.APOLLO -> apolloTheatreColors(dark)
    MythPalette.POSEIDON -> poseidonMarineColors(dark)
    MythPalette.NYX -> nyxCelestialColors(dark)
    MythPalette.HEPHAESTUS -> hephaestusBronzeColors(dark)
}

fun mythActionTokens(palette: MythPalette): MythActionTokens = when (palette) {
    MythPalette.APOLLO -> MythActionTokens(
        fill = ApolloActionFill,
        ink = ApolloActionInk,
        edge = ApolloActionEdge,
    )
    MythPalette.POSEIDON -> MythActionTokens(
        fill = AegeanDeep,
        ink = AegeanFoam,
        edge = AegeanBrass,
    )
    MythPalette.NYX -> MythActionTokens(
        fill = NyxIndigo,
        ink = NyxStarlight,
        edge = NyxSilver,
    )
    MythPalette.HEPHAESTUS -> MythActionTokens(
        fill = ForgeCharcoal,
        ink = ForgeAsh,
        edge = ForgeBronze,
    )
}
