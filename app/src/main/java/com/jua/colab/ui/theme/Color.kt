package com.jua.colab.ui.theme

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

// ── Nocturne palette ─────────────────────────────────────────────────────────
// Violet-black obsidian canvas with an electric-violet primary identity,
// neon-aqua MCP accent, and Colab ember amber demoted to a warm tertiary.
// Legacy token names (Obsidian*, ColabAmber*, Mcp*) are kept so every existing
// reference keeps compiling; they now carry the Nocturne values.

// ── Canvas & surfaces (violet-tinted obsidian) ──────────────────────────────
val ObsidianBg = Color(0xFF0A0714)
val ObsidianSurface = Color(0xFF120E20)
val ObsidianSurfaceVariant = Color(0xFF1A1430)
val ObsidianSurfaceHigh = Color(0xFF2A2149)
val ObsidianOutline = Color(0xFF3B3266)

val ObsidianSurfaceLowest = Color(0xFF050310)
val ObsidianSurfaceContainer = Color(0xFF171129)
val ObsidianSurfaceContainerHigh = Color(0xFF221A3C)
val ObsidianOutlineVariant = Color(0xFF2C2450)
val ObsidianOnSurface = Color(0xFFF1ECFF)
val ObsidianOnSurfaceVariant = Color(0xFFA99DCB)

// ── Primary: electric violet (Nova) ─────────────────────────────────────────
val NovaViolet = Color(0xFF8B5CF6)
val NovaVioletLight = Color(0xFFA78BFA)
val NovaVioletDeep = Color(0xFF5B21B6)
val NovaVioletContainer = Color(0xFF2A1B5E)
val NovaVioletOnContainer = Color(0xFFE9DEFF)

/** Text/icon colour that sits on top of BrandBrush (violet gradient). */
val OnBrandGradient = Color(0xFFFCFAFF)

/** Text/icon colour that sits on top of McpBrush (aqua gradient). */
val OnAquaGradient = Color(0xFF032B27)

// ── Colab ember amber (warm tertiary accent) ────────────────────────────────
val ColabAmber = Color(0xFFF9AB00)
val ColabAmberDark = Color(0xFF3A2A05)
val ColabAmberSoft = Color(0xFFFFD573)
val ColabAmberLight = Color(0xFFFFC94D)
val ColabAmberDeep = Color(0xFFE65100)

// ── MCP bridge accent: neon aqua ────────────────────────────────────────────
val McpCyan = Color(0xFF2DE1C2)
val McpCyanContainer = Color(0xFF063631)
val McpCyanText = Color(0xFFA5FFEF)
val McpCyanDeep = Color(0xFF0D9E8C)
val McpTeal = Color(0xFF2DD4BF)

// ── Status ───────────────────────────────────────────────────────────────────
val StatusGreen = Color(0xFF34D399)
val StatusGreenContainer = Color(0xFF0C3527)
val StatusRed = Color(0xFFF87171)
val NeonStatusRed = Color(0xFFFF2E4D)
val StatusRedContainer = Color(0xFF3D1416)
val StatusWarning = Color(0xFFFBBF24)
val StatusWarningContainer = Color(0xFF3A2A05)

// ── Code syntax accents (Dracula-inspired, tuned for the violet canvas) ─────
val CodeKeyword = Color(0xFFFF79C6)
val CodeString = Color(0xFFF1FA8C)
val CodeComment = Color(0xFF8B84B5)
val CodeNumber = Color(0xFFBD93F9)
val CodeDecorator = Color(0xFFFFB86C)
val CodeFunction = Color(0xFF50FA7B)
val CodeProperty = Color(0xFF8BE9FD)
val CodePunctuation = Color(0xFF9FA3C8)

// ── Light theme counterparts (violet-tinted) ────────────────────────────────
val LightCanvas = Color(0xFFF6F4FD)
val LightSurface = Color(0xFFFFFFFF)
val LightSurfaceVariant = Color(0xFFECE9F6)
val LightOutline = Color(0xFFD8D1EC)

val LightSurfaceContainer = Color(0xFFF1EEFB)
val LightSurfaceContainerHigh = Color(0xFFE7E2F8)
val LightOnSurfaceVariant = Color(0xFF5A5375)

val LightVioletPrimary = Color(0xFF6D28D9)
val LightVioletContainer = Color(0xFFEDE9FE)
val LightVioletOnContainer = Color(0xFF3B0764)

val LightAquaSecondary = Color(0xFF0F766E)
val LightAquaContainer = Color(0xFFCFFAF2)
val LightAquaOnContainer = Color(0xFF04352E)

val LightAmberTertiary = Color(0xFFB45309)
val LightAmberContainer = Color(0xFFFEF3C7)
val LightAmberOnContainer = Color(0xFF451A03)

// ── Signature brushes ───────────────────────────────────────────────────────

/** Nova violet gradient — primary actions, run buttons, hero marks. */
val BrandBrush: Brush = Brush.linearGradient(
    colors = listOf(NovaVioletLight, NovaViolet, NovaVioletDeep),
    start = Offset(0f, 0f),
    end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
)

/** MCP aqua gradient — bridge actions, agent highlights. */
val McpBrush: Brush = Brush.linearGradient(
    colors = listOf(Color(0xFF7FF7E3), McpCyan, McpCyanDeep),
    start = Offset(0f, 0f),
    end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
)

/** Ember amber gradient — warm Colab accent, image/markdown badges. */
val EmberBrush: Brush = Brush.linearGradient(
    colors = listOf(ColabAmberLight, ColabAmber, ColabAmberDeep),
    start = Offset(0f, 0f),
    end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
)

/** Aurora wash — ambient glows, auth hero, bridge hero card. */
val AuroraBrush: Brush = Brush.linearGradient(
    colors = listOf(
        NovaViolet.copy(alpha = 0.90f),
        McpCyan.copy(alpha = 0.85f),
        ColabAmber.copy(alpha = 0.85f)
    ),
    start = Offset(0f, 0f),
    end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
)

/** Soft radial glow in a brand colour, fading to transparent. */
fun glowBrush(color: Color, alpha: Float): Brush = Brush.radialGradient(
    colors = listOf(color.copy(alpha = alpha), Color.Transparent)
)
