package com.example

import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources

/**
 * Shared Panel & Icon Style engine applied identically across:
 * 1) Floating Shortcuts Sidebar / Popup Panel ([FloatingService])
 * 2) Screen Text Copy & Selection Toolbar ([InlineTextOverlayController])
 *
 * Enforces circular icon rings (no outer square/rounded-rect tiles), pure bare
 * neon-glowing icons for "Neo Glow", Android "Quick Settings" circular tiles,
 * distinct metallic/gloss/duo-tone/outline styles, high-contrast Copy icon tinting,
 * and dynamic circular icon sizing.
 */
object PanelIconStyleHelper {

    const val DEFAULT_STYLE = "Quick Settings"
    const val PREF_ICON_CIRCLE_SIZE = "icon_circle_size_dp"
    const val PREF_SHORTCUT_ICON_SIZE_PRESET = "shortcut_icon_size_preset"
    const val PREF_APPLY_CUSTOM_ACCENT_COLOR = "apply_custom_accent_color"
    const val MIN_ICON_CIRCLE_SIZE_DP = 24
    const val MAX_ICON_CIRCLE_SIZE_DP = 46
    const val DEFAULT_ICON_CIRCLE_SIZE_DP = 32

    private val HIGH_CONTRAST_DARK_INK = Color.parseColor("#111827")
    private val QUICK_SETTINGS_PANEL_COLOR = Color.parseColor("#352930")
    private val QUICK_SETTINGS_TILE_COLOR = Color.parseColor("#221A1F")
    private val QUICK_SETTINGS_LABEL_COLOR = Color.parseColor("#F3EFF1")
    private val NEO_GLOW_DEFAULT_CYAN = Color.parseColor("#00E5FF")

    val ICON_STYLES = listOf(
        "Quick Settings",
        "Pure Liquid",
        "Chrome Metallic",
        "Sapphire Gloss",
        "Vibrant Duo-Tone",
        "Neo Glow",
        "Chrome Gloss Circle",
        "Aurora Crystal",
        "Solar Neon Ring",
        "Neon Glow Icons",
        "Duo-Tone Vibrant",
        "Bold Sharp Outline",
        "Liquid Chrome / Metallic",
        "Soft Pastel Pill"
    )

    val LEGACY_STYLES = listOf(
        "Liquid Glass",
        "Cyber Outline"
    )

    val ALL_STYLES: List<String> = ICON_STYLES + LEGACY_STYLES

    fun getSelectedStyle(context: Context): String {
        val prefs = context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString("icon_pack", DEFAULT_STYLE)
        return if (!raw.isNullOrBlank() && ALL_STYLES.contains(raw)) raw else DEFAULT_STYLE
    }

    fun isApplyCustomAccentColorEnabled(prefs: SharedPreferences): Boolean {
        return prefs.getBoolean(PREF_APPLY_CUSTOM_ACCENT_COLOR, false)
    }

    fun isApplyCustomAccentColorEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
        return isApplyCustomAccentColorEnabled(prefs)
    }

    fun setApplyCustomAccentColorEnabled(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(PREF_APPLY_CUSTOM_ACCENT_COLOR, enabled).apply()
    }

    fun getIconCircleSizeDp(context: Context): Int {
        val prefs = context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(PREF_ICON_CIRCLE_SIZE, DEFAULT_ICON_CIRCLE_SIZE_DP)
            .coerceIn(MIN_ICON_CIRCLE_SIZE_DP, MAX_ICON_CIRCLE_SIZE_DP)
    }

    fun getShortcutIconPresetScale(context: Context): Float {
        val prefs = context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
        return presetToScale(prefs.getString(PREF_SHORTCUT_ICON_SIZE_PRESET, "Extra Large") ?: "Extra Large")
    }

    fun presetToIconDp(preset: String): Float = when (preset) {
        "Small" -> 20f
        "Medium" -> 24f
        "Large" -> 29f
        "Extra Large" -> 36f
        else -> 24f
    }

    fun presetToScale(preset: String): Float = when (preset) {
        "Small" -> 20f / 24f
        "Medium" -> 1.0f
        "Large" -> 29f / 24f
        "Extra Large" -> 36f / 24f
        else -> 1.0f
    }

    fun isBareIconStyle(style: String): Boolean = style == "Neo Glow" || style == "Sapphire Gloss"

    fun isRoundedSquareOutlineStyle(style: String): Boolean = style == "Cyber Outline"

    fun isLightPanelStyle(style: String): Boolean = false

    fun getDarkAdaptiveColor(accentColor: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(accentColor, hsv)
        hsv[1] = (hsv[1] * 0.85f).coerceIn(0.25f, 0.90f)
        hsv[2] = 0.24f
        return Color.HSVToColor(255, hsv)
    }

    fun getStyleSignatureColor(style: String): Int = when (style) {
        "Quick Settings" -> QUICK_SETTINGS_LABEL_COLOR
        "Pure Liquid" -> Color.WHITE
        "Chrome Metallic" -> Color.parseColor("#E2E8F0")
        "Sapphire Gloss" -> Color.parseColor("#60A5FA")
        "Vibrant Duo-Tone" -> Color.parseColor("#EC4899")
        "Neo Glow" -> NEO_GLOW_DEFAULT_CYAN
        "Chrome Gloss Circle" -> Color.parseColor("#E2E8F0")
        "Aurora Crystal" -> Color.parseColor("#67E8F9")
        "Solar Neon Ring" -> Color.parseColor("#F59E0B")
        "Neon Glow Icons" -> Color.parseColor("#22D3EE")
        "Duo-Tone Vibrant" -> Color.parseColor("#A855F7")
        "Bold Sharp Outline" -> Color.parseColor("#F8FAFC")
        "Liquid Chrome / Metallic" -> Color.parseColor("#93C5FD")
        "Soft Pastel Pill" -> Color.parseColor("#C4B5FD")
        "Liquid Glass" -> Color.WHITE
        "Cyber Outline" -> NEO_GLOW_DEFAULT_CYAN
        else -> NEO_GLOW_DEFAULT_CYAN
    }

    fun resolvePanelAccentColor(
        style: String,
        accentColor: Int,
        useCustomAccent: Boolean = false
    ): Int {
        return if (useCustomAccent) {
            brightenAccent(accentColor)
        } else {
            getStyleSignatureColor(style)
        }
    }

    fun getPreviewSwatchColor(
        style: String,
        accentColor: Int,
        useCustomAccent: Boolean = false
    ): Int {
        if (useCustomAccent) {
            return if (style == "Pure Liquid") {
                Color.argb(120, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
            } else {
                accentColor
            }
        }
        return when (style) {
            "Quick Settings" -> QUICK_SETTINGS_PANEL_COLOR
            "Pure Liquid" -> Color.argb(64, 224, 247, 255)
            "Chrome Metallic" -> Color.parseColor("#E2E8F0")
            "Sapphire Gloss" -> Color.parseColor("#2563EB")
            "Vibrant Duo-Tone" -> Color.parseColor("#EC4899")
            "Neo Glow" -> NEO_GLOW_DEFAULT_CYAN
            "Chrome Gloss Circle" -> Color.parseColor("#94A3B8")
            "Aurora Crystal" -> Color.parseColor("#67E8F9")
            "Solar Neon Ring" -> Color.parseColor("#F59E0B")
            "Neon Glow Icons" -> Color.parseColor("#22D3EE")
            "Duo-Tone Vibrant" -> Color.parseColor("#A855F7")
            "Bold Sharp Outline" -> Color.parseColor("#F8FAFC")
            "Liquid Chrome / Metallic" -> Color.parseColor("#93C5FD")
            "Soft Pastel Pill" -> Color.parseColor("#C4B5FD")
            "Liquid Glass" -> Color.parseColor("#E2E8F0")
            "Cyber Outline" -> NEO_GLOW_DEFAULT_CYAN
            else -> NEO_GLOW_DEFAULT_CYAN
        }
    }

    fun buildPanelBackground(
        style: String,
        accentColor: Int,
        density: Float,
        cornerRadiusDp: Float = 16f,
        useCustomAccent: Boolean = false
    ): GradientDrawable {
        val luminousAccent = brightenAccent(accentColor)
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            when (style) {
                "Quick Settings" -> {
                    setColor(QUICK_SETTINGS_PANEL_COLOR)
                    cornerRadius = cornerRadiusDp.coerceAtLeast(24f) * density
                    if (useCustomAccent) {
                        setStroke(
                            (1.2f * density).toInt().coerceAtLeast(1),
                            mixColor(Color.parseColor("#544070"), luminousAccent, 0.55f, alphaOverride = 210)
                        )
                    } else {
                        setStroke(0, Color.TRANSPARENT)
                    }
                }
                "Pure Liquid" -> {
                    orientation = GradientDrawable.Orientation.TOP_BOTTOM
                    val deepBlack = Color.argb(235, 9, 9, 11) // Color(0xFF09090B).copy(alpha = 0.92f)
                    colors = intArrayOf(
                        deepBlack,
                        deepBlack
                    )
                    cornerRadius = cornerRadiusDp.coerceAtLeast(24f) * density
                    setStroke(
                        (1.1f * density).toInt().coerceAtLeast(1),
                        if (useCustomAccent) {
                            mixColor(Color.WHITE, luminousAccent, 0.50f, alphaOverride = 135)
                        } else {
                            Color.argb(90, 255, 255, 255)
                        }
                    )
                }
                "Chrome Metallic" -> {
                    orientation = GradientDrawable.Orientation.TL_BR
                    colors = intArrayOf(
                        Color.parseColor("#F318202C"),
                        Color.parseColor("#F3263142"),
                        Color.parseColor("#F3151C26")
                    )
                    cornerRadius = cornerRadiusDp.coerceAtLeast(20f) * density
                    setStroke(
                        (1.5f * density).toInt().coerceAtLeast(1),
                        if (useCustomAccent) mixColor(Color.parseColor("#CBD5E1"), luminousAccent, 0.60f)
                        else Color.parseColor("#CBD5E1")
                    )
                }
                "Sapphire Gloss" -> {
                    orientation = GradientDrawable.Orientation.TOP_BOTTOM
                    colors = intArrayOf(
                        if (useCustomAccent) mixColor(Color.parseColor("#F40D1E42"), accentColor, 0.16f, alphaOverride = 244)
                        else Color.parseColor("#F40D1E42"),
                        Color.parseColor("#F4081229")
                    )
                    cornerRadius = cornerRadiusDp.coerceAtLeast(20f) * density
                    setStroke(
                        (1.6f * density).toInt().coerceAtLeast(1),
                        if (useCustomAccent) luminousAccent else Color.parseColor("#60A5FA")
                    )
                }
                "Vibrant Duo-Tone" -> {
                    orientation = GradientDrawable.Orientation.TL_BR
                    colors = intArrayOf(
                        if (useCustomAccent) mixColor(Color.parseColor("#F4190F2D"), accentColor, 0.18f, alphaOverride = 244)
                        else Color.parseColor("#F4190F2D"),
                        Color.parseColor("#F4111B33")
                    )
                    cornerRadius = cornerRadiusDp.coerceAtLeast(20f) * density
                    setStroke(
                        (1.6f * density).toInt().coerceAtLeast(1),
                        if (useCustomAccent) luminousAccent else Color.parseColor("#EC4899")
                    )
                }
                "Neo Glow" -> {
                    setColor(Color.argb(224, 7, 19, 30)) // Color(0xFF07131E).copy(alpha = 0.88f)
                    cornerRadius = cornerRadiusDp.coerceAtLeast(20f) * density
                    setStroke(
                        (1.5f * density).toInt().coerceAtLeast(1),
                        if (useCustomAccent) luminousAccent else NEO_GLOW_DEFAULT_CYAN
                    )
                }
                "Chrome Gloss Circle" -> {
                    orientation = GradientDrawable.Orientation.TL_BR
                    colors = intArrayOf(
                        Color.parseColor("#F4263244"),
                        Color.parseColor("#F4131A26"),
                        Color.parseColor("#F42C3B52")
                    )
                    cornerRadius = cornerRadiusDp.coerceAtLeast(22f) * density
                    setStroke(
                        (1.6f * density).toInt().coerceAtLeast(1),
                        if (useCustomAccent) mixColor(Color.parseColor("#E2E8F0"), luminousAccent, 0.60f)
                        else Color.parseColor("#E2E8F0")
                    )
                }
                "Aurora Crystal" -> {
                    orientation = GradientDrawable.Orientation.TL_BR
                    colors = intArrayOf(
                        Color.parseColor("#F20F172A"),
                        if (useCustomAccent) mixColor(Color.parseColor("#F2171A38"), accentColor, 0.20f, alphaOverride = 242)
                        else Color.parseColor("#F2171A38"),
                        Color.parseColor("#F20E1E36")
                    )
                    cornerRadius = cornerRadiusDp.coerceAtLeast(20f) * density
                    setStroke(
                        (1.8f * density).toInt().coerceAtLeast(1),
                        if (useCustomAccent) luminousAccent else Color.parseColor("#67E8F9")
                    )
                }
                "Solar Neon Ring" -> {
                    setColor(Color.parseColor("#F5090D18"))
                    cornerRadius = cornerRadiusDp.coerceAtLeast(20f) * density
                    setStroke(
                        (2.0f * density).toInt().coerceAtLeast(1),
                        if (useCustomAccent) luminousAccent else Color.parseColor("#F59E0B")
                    )
                }
                "Neon Glow Icons" -> {
                    setColor(Color.parseColor("#F5070B18"))
                    cornerRadius = cornerRadiusDp.coerceAtLeast(18f) * density
                    setStroke(
                        (2.0f * density).toInt().coerceAtLeast(1),
                        if (useCustomAccent) luminousAccent else Color.parseColor("#22D3EE")
                    )
                }
                "Duo-Tone Vibrant" -> {
                    orientation = GradientDrawable.Orientation.TL_BR
                    colors = intArrayOf(
                        Color.parseColor("#F4131C31"),
                        if (useCustomAccent) mixColor(Color.parseColor("#F41E1336"), accentColor, 0.20f, alphaOverride = 244)
                        else Color.parseColor("#F41E1336")
                    )
                    cornerRadius = cornerRadiusDp.coerceAtLeast(18f) * density
                    setStroke(
                        (1.6f * density).toInt().coerceAtLeast(1),
                        if (useCustomAccent) luminousAccent else Color.parseColor("#A855F7")
                    )
                }
                "Bold Sharp Outline" -> {
                    setColor(Color.parseColor("#F5090D16"))
                    cornerRadius = cornerRadiusDp.coerceAtLeast(18f) * density
                    setStroke(
                        (2.0f * density).toInt().coerceAtLeast(1),
                        if (useCustomAccent) luminousAccent else Color.parseColor("#F8FAFC")
                    )
                }
                "Liquid Chrome / Metallic" -> {
                    orientation = GradientDrawable.Orientation.TL_BR
                    colors = intArrayOf(
                        Color.parseColor("#F21B2432"),
                        Color.parseColor("#F22A374C"),
                        Color.parseColor("#F2141B26")
                    )
                    cornerRadius = cornerRadiusDp.coerceAtLeast(18f) * density
                    setStroke(
                        (1.6f * density).toInt().coerceAtLeast(1),
                        if (useCustomAccent) luminousAccent else Color.parseColor("#93C5FD")
                    )
                }
                "Soft Pastel Pill" -> {
                    setColor(
                        if (useCustomAccent) mixColor(Color.parseColor("#F21E1B3A"), accentColor, 0.16f, alphaOverride = 242)
                        else Color.parseColor("#F21E1B3A")
                    )
                    cornerRadius = cornerRadiusDp.coerceAtLeast(24f) * density
                    setStroke(
                        (1.5f * density).toInt().coerceAtLeast(1),
                        if (useCustomAccent) luminousAccent else Color.parseColor("#C4B5FD")
                    )
                }
                "Liquid Glass" -> {
                    setColor(Color.parseColor("#CC0E1A2B"))
                    cornerRadius = 26f * density
                    setStroke(
                        (1.5f * density).toInt().coerceAtLeast(1),
                        if (useCustomAccent) mixColor(Color.WHITE, luminousAccent, 0.65f, alphaOverride = 165)
                        else Color.argb(135, 255, 255, 255)
                    )
                }
                "Cyber Outline" -> {
                    setColor(Color.parseColor("#F20F172A"))
                    cornerRadius = cornerRadiusDp.coerceAtLeast(20f) * density
                    setStroke(
                        (2.0f * density).toInt().coerceAtLeast(1),
                        if (useCustomAccent) luminousAccent else NEO_GLOW_DEFAULT_CYAN
                    )
                }
                else -> {
                    setColor(Color.parseColor("#F20F172A"))
                    cornerRadius = cornerRadiusDp * density
                    setStroke(
                        (1.5f * density).toInt().coerceAtLeast(1),
                        if (useCustomAccent) luminousAccent else NEO_GLOW_DEFAULT_CYAN
                    )
                }
            }
        }
    }

    fun isBadgeFillLight(
        style: String,
        accentColor: Int,
        isHighlighted: Boolean,
        useCustomAccent: Boolean = false
    ): Boolean {
        val highlightedFill = when (style) {
            "Quick Settings" -> if (useCustomAccent) brightenAccent(accentColor) else Color.parseColor("#A8C7FA")
            else -> if (useCustomAccent) brightenAccent(accentColor) else getStyleSignatureColor(style)
        }
        return when (style) {
            "Chrome Metallic" -> true
            "Aurora Crystal" -> useCustomAccent && isColorLight(accentColor)
            "Quick Settings" -> isHighlighted && isColorLight(highlightedFill)
            "Pure Liquid", "Sapphire Gloss", "Vibrant Duo-Tone", "Chrome Gloss Circle",
            "Solar Neon Ring", "Neon Glow Icons", "Bold Sharp Outline", "Liquid Chrome / Metallic",
            "Soft Pastel Pill", "Neo Glow" -> false
            "Duo-Tone Vibrant", "Liquid Glass", "Cyber Outline" -> isHighlighted && isColorLight(highlightedFill)
            else -> isHighlighted && isColorLight(highlightedFill)
        }
    }

    fun resolveIconTint(
        style: String,
        accentColor: Int,
        isEmpty: Boolean = false,
        isHighlighted: Boolean = false,
        defaultTint: Int = Color.WHITE,
        useCustomAccent: Boolean = false
    ): Int {
        if (isEmpty) return Color.parseColor("#64748B")
        val luminousAccent = brightenAccent(accentColor)
        if (isHighlighted) {
            return if (isBadgeFillLight(style, accentColor, isHighlighted = true, useCustomAccent = useCustomAccent)) {
                HIGH_CONTRAST_DARK_INK
            } else {
                Color.WHITE
            }
        }
        if (useCustomAccent) {
            return when (style) {
                "Chrome Metallic" -> if (isColorLight(accentColor)) {
                    getDarkAdaptiveColor(accentColor)
                } else {
                    mixColor(HIGH_CONTRAST_DARK_INK, accentColor, 0.70f)
                }
                "Aurora Crystal" -> if (isColorLight(accentColor)) {
                    getDarkAdaptiveColor(accentColor)
                } else {
                    luminousAccent
                }
                else -> luminousAccent
            }
        }
        return when (style) {
            "Quick Settings" -> Color.WHITE
            "Pure Liquid" -> Color.WHITE
            "Chrome Metallic" -> HIGH_CONTRAST_DARK_INK
            "Sapphire Gloss" -> Color.parseColor("#93C5FD")
            "Vibrant Duo-Tone" -> Color.WHITE
            "Neo Glow" -> NEO_GLOW_DEFAULT_CYAN
            "Chrome Gloss Circle" -> Color.parseColor("#F8FAFC")
            "Aurora Crystal" -> Color.parseColor("#ECFEFF")
            "Solar Neon Ring" -> Color.parseColor("#FDE68A")
            "Neon Glow Icons" -> Color.parseColor("#22D3EE")
            "Duo-Tone Vibrant" -> Color.WHITE
            "Bold Sharp Outline" -> Color.WHITE
            "Liquid Chrome / Metallic" -> Color.parseColor("#E0F2FE")
            "Soft Pastel Pill" -> Color.parseColor("#F5F3FF")
            "Liquid Glass" -> Color.WHITE
            "Cyber Outline" -> if (defaultTint != Color.WHITE && defaultTint != Color.parseColor("#F8FAFC")) {
                defaultTint
            } else {
                NEO_GLOW_DEFAULT_CYAN
            }
            else -> if (defaultTint != Color.WHITE) defaultTint else NEO_GLOW_DEFAULT_CYAN
        }
    }

    fun resolveTileLabelColor(style: String, isEmpty: Boolean = false): Int {
        if (isEmpty) return Color.parseColor("#64748B")
        return when {
            style == "Quick Settings" -> QUICK_SETTINGS_LABEL_COLOR
            isLightPanelStyle(style) -> Color.parseColor("#0F172A")
            else -> Color.WHITE
        }
    }

    fun buildBorderlessRippleDrawable(style: String): RippleDrawable {
        val rippleColor = ColorStateList.valueOf(
            if (isLightPanelStyle(style)) Color.argb(40, 15, 23, 42) else Color.argb(64, 255, 255, 255)
        )
        return RippleDrawable(rippleColor, null, null)
    }

    fun buildIconBadgeDrawable(
        style: String,
        accentColor: Int,
        density: Float,
        isEmpty: Boolean = false,
        isHighlighted: Boolean = false,
        cornerRadiusDp: Float = 14f,
        isCircularRing: Boolean = true,
        useCustomAccent: Boolean = false
    ): Drawable {
        if (isBareIconStyle(style)) {
            return buildBorderlessRippleDrawable(style)
        }

        val luminousAccent = brightenAccent(accentColor)
        val effectiveRingAccent = if (useCustomAccent) luminousAccent else getStyleSignatureColor(style)
        val r = Color.red(effectiveRingAccent)
        val g = Color.green(effectiveRingAccent)
        val b = Color.blue(effectiveRingAccent)

        fun applyCircleGeometry(gd: GradientDrawable) {
            // Circular ring across all ring styles (never outer square/rounded-rect box)
            gd.shape = GradientDrawable.OVAL
        }

        val baseDrawable: Drawable = when (style) {
            "Quick Settings" -> GradientDrawable().apply {
                applyCircleGeometry(this)
                when {
                    isEmpty -> {
                        setColor(Color.argb(140, 34, 26, 31))
                        setStroke(0, Color.TRANSPARENT)
                    }
                    isHighlighted -> {
                        val activeFill = if (useCustomAccent) luminousAccent else Color.parseColor("#A8C7FA")
                        setColor(activeFill)
                        setStroke(0, Color.TRANSPARENT)
                    }
                    else -> {
                        // Solid dark cocoa-charcoal circle with zero border matching Quick Settings reference
                        setColor(QUICK_SETTINGS_TILE_COLOR)
                        setStroke(0, Color.TRANSPARENT)
                    }
                }
            }
            "Pure Liquid" -> {
                val rimColor = if (useCustomAccent) {
                    mixColor(Color.WHITE, luminousAccent, 0.55f, alphaOverride = if (isEmpty) 55 else 135)
                } else {
                    Color.argb(if (isEmpty) 46 else 90, 255, 255, 255)
                }
                val waterGlass = GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(
                        Color.argb(if (isEmpty) 14 else 28, 255, 255, 255), // ~0.10f water specular
                        Color.argb(if (isEmpty) 10 else 24, 240, 248, 255), // ~0.10f clear water center
                        Color.argb(if (isEmpty) 14 else 26, 255, 255, 255)  // ~0.10f lower rim sheen
                    )
                ).apply {
                    applyCircleGeometry(this)
                    setStroke((1.1f * density).toInt().coerceAtLeast(1), rimColor)
                }
                val specularRim = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(
                        Color.argb(40, 255, 255, 255),
                        Color.argb(8, 255, 255, 255),
                        Color.TRANSPARENT
                    )
                ).apply { applyCircleGeometry(this) }
                LayerDrawable(arrayOf(waterGlass, specularRim)).apply {
                    val pad = (1.0f * density).toInt().coerceAtLeast(1)
                    setLayerInset(1, pad, pad, pad, pad * 3)
                }
            }
            "Chrome Metallic" -> {
                val baseSilver = GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(
                        if (isEmpty) Color.parseColor("#FF475569") else Color.parseColor("#FFF8FAFC"),
                        if (isEmpty) Color.parseColor("#FF334155") else if (useCustomAccent) mixColor(Color.parseColor("#FFCBD5E1"), luminousAccent, 0.22f) else Color.parseColor("#FFCBD5E1"),
                        if (isEmpty) Color.parseColor("#FF1E293B") else if (useCustomAccent) mixColor(Color.parseColor("#FF94A3B8"), luminousAccent, 0.26f) else Color.parseColor("#FF94A3B8"),
                        if (isEmpty) Color.parseColor("#FF334155") else Color.parseColor("#FFE2E8F0")
                    )
                ).apply {
                    applyCircleGeometry(this)
                    setStroke(
                        (1.6f * density).toInt().coerceAtLeast(1),
                        when {
                            isHighlighted && useCustomAccent -> luminousAccent
                            useCustomAccent -> mixColor(Color.WHITE, luminousAccent, 0.55f)
                            else -> Color.WHITE
                        }
                    )
                }
                val topRim = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(Color.argb(135, 255, 255, 255), Color.TRANSPARENT)
                ).apply { applyCircleGeometry(this) }
                LayerDrawable(arrayOf(baseSilver, topRim))
            }
            "Vibrant Duo-Tone" -> GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                when {
                    isEmpty -> intArrayOf(
                        Color.parseColor("#FF1E293B"),
                        Color.parseColor("#FF0F172A"),
                        Color.parseColor("#FF0F172A")
                    )
                    useCustomAccent -> intArrayOf(
                        mixColor(Color.parseColor("#FF190F2D"), accentColor, 0.28f),
                        Color.parseColor("#FF1E1B4B"),
                        mixColor(Color.parseColor("#FF111B33"), luminousAccent, 0.24f)
                    )
                    isHighlighted -> intArrayOf(
                        Color.parseColor("#FFEC4899"),
                        Color.parseColor("#FFA855F7"),
                        Color.parseColor("#FF06B6D4")
                    )
                    else -> intArrayOf(
                        Color.parseColor("#FFEC4899"),
                        Color.parseColor("#FF6366F1"),
                        Color.parseColor("#FF06B6D4")
                    )
                }
            ).apply {
                applyCircleGeometry(this)
                setStroke(
                    (1.4f * density).toInt().coerceAtLeast(1),
                    when {
                        isEmpty -> Color.parseColor("#334155")
                        useCustomAccent -> luminousAccent
                        else -> Color.parseColor("#F9A8D4")
                    }
                )
            }
            "Chrome Gloss Circle" -> {
                val metallicBase = GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(
                        if (useCustomAccent) mixColor(Color.parseColor("#FF94A3B8"), luminousAccent, 0.28f) else Color.parseColor("#FF94A3B8"),
                        Color.parseColor("#FF1E293B"),
                        if (useCustomAccent) mixColor(Color.parseColor("#FF64748B"), luminousAccent, 0.28f) else Color.parseColor("#FF64748B"),
                        Color.parseColor("#FF0F172A")
                    )
                ).apply {
                    applyCircleGeometry(this)
                    setStroke(
                        (1.5f * density).toInt().coerceAtLeast(1),
                        if (useCustomAccent) luminousAccent else Color.parseColor("#F1F5F9")
                    )
                }
                val glossSheen = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(
                        Color.argb(if (isHighlighted) 170 else 130, 255, 255, 255),
                        Color.argb(16, 255, 255, 255),
                        Color.TRANSPARENT
                    )
                ).apply { applyCircleGeometry(this) }
                LayerDrawable(arrayOf(metallicBase, glossSheen)).apply {
                    val pad = (1.5f * density).toInt().coerceAtLeast(1)
                    setLayerInset(1, pad, pad, pad, pad * 2)
                }
            }
            "Aurora Crystal" -> {
                val auroraSheen = GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    if (isEmpty) {
                        intArrayOf(Color.parseColor("#FF334155"), Color.parseColor("#FF475569"))
                    } else if (useCustomAccent) {
                        intArrayOf(
                            luminousAccent,
                            Color.parseColor("#FFA855F7"),
                            mixColor(Color.parseColor("#FF38BDF8"), luminousAccent, 0.50f)
                        )
                    } else {
                        intArrayOf(
                            Color.parseColor("#FF22D3EE"),
                            Color.parseColor("#FFA855F7"),
                            Color.parseColor("#FFF472B6"),
                            Color.parseColor("#FF38BDF8")
                        )
                    }
                ).apply { applyCircleGeometry(this) }
                val lightCrystal = useCustomAccent && isColorLight(accentColor)
                val innerCrystal = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    when {
                        isEmpty -> intArrayOf(Color.parseColor("#FF1E293B"), Color.parseColor("#FF0F172A"))
                        lightCrystal -> intArrayOf(Color.parseColor("#FFF8FAFC"), mixColor(Color.parseColor("#FFE0F2FE"), luminousAccent, 0.22f))
                        useCustomAccent -> intArrayOf(Color.parseColor("#F5111827"), mixColor(Color.parseColor("#F51E1B4B"), accentColor, 0.22f, alphaOverride = 245))
                        else -> intArrayOf(Color.parseColor("#F5111827"), Color.parseColor("#F51E1B4B"))
                    }
                ).apply {
                    applyCircleGeometry(this)
                    setStroke(
                        (0.9f * density).toInt().coerceAtLeast(1),
                        if (useCustomAccent) mixColor(Color.WHITE, luminousAccent, 0.55f, alphaOverride = 180)
                        else Color.argb(145, 255, 255, 255)
                    )
                }
                val ringPx = (1.8f * density).toInt().coerceAtLeast(1)
                LayerDrawable(arrayOf(auroraSheen, innerCrystal)).apply {
                    setLayerInset(1, ringPx, ringPx, ringPx, ringPx)
                }
            }
            "Solar Neon Ring" -> {
                val solarRim = if (useCustomAccent) luminousAccent else Color.parseColor("#FBBF24")
                val solarCore = if (useCustomAccent) luminousAccent else Color.parseColor("#22D3EE")
                val outerHalo = GradientDrawable().apply {
                    applyCircleGeometry(this)
                    setColor(Color.argb(if (isHighlighted) 120 else 44, Color.red(solarRim), Color.green(solarRim), Color.blue(solarRim)))
                    setStroke((1.6f * density).toInt().coerceAtLeast(1), solarRim)
                }
                val innerCore = GradientDrawable().apply {
                    applyCircleGeometry(this)
                    setColor(Color.parseColor("#F20F172A"))
                    setStroke((1.4f * density).toInt().coerceAtLeast(1), solarCore)
                }
                val insetPx = (2f * density).toInt().coerceAtLeast(1)
                LayerDrawable(arrayOf(outerHalo, innerCore)).apply {
                    setLayerInset(1, insetPx, insetPx, insetPx, insetPx)
                }
            }
            "Neon Glow Icons" -> {
                val coreColor = if (useCustomAccent) luminousAccent else Color.parseColor("#22D3EE")
                val auraStroke = if (useCustomAccent) {
                    Color.argb(175, Color.red(luminousAccent), Color.green(luminousAccent), Color.blue(luminousAccent))
                } else {
                    Color.argb(175, 168, 85, 247)
                }
                val aura = GradientDrawable().apply {
                    applyCircleGeometry(this)
                    setColor(Color.argb(if (isHighlighted) 110 else 44, Color.red(coreColor), Color.green(coreColor), Color.blue(coreColor)))
                    setStroke((1.6f * density).toInt().coerceAtLeast(1), auraStroke)
                }
                val core = GradientDrawable().apply {
                    applyCircleGeometry(this)
                    setColor(Color.parseColor("#EB090F20"))
                    setStroke(
                        (1.5f * density).toInt().coerceAtLeast(1),
                        if (isEmpty) Color.parseColor("#334155") else coreColor
                    )
                }
                val insetPx = (1.5f * density).toInt().coerceAtLeast(1)
                LayerDrawable(arrayOf(aura, core)).apply {
                    setLayerInset(1, insetPx, insetPx, insetPx, insetPx)
                }
            }
            "Duo-Tone Vibrant" -> GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                when {
                    isEmpty -> intArrayOf(Color.parseColor("#FF1E293B"), Color.parseColor("#FF0F172A"))
                    useCustomAccent -> intArrayOf(
                        mixColor(Color.parseColor("#FF131C31"), accentColor, 0.28f),
                        Color.parseColor("#FF1E1336")
                    )
                    isHighlighted -> intArrayOf(Color.parseColor("#FF00E5FF"), Color.parseColor("#FF7C3AED"))
                    else -> intArrayOf(
                        Color.argb(145, 0, 229, 255),
                        Color.argb(145, 168, 85, 247)
                    )
                }
            ).apply {
                applyCircleGeometry(this)
                setStroke(
                    (1.4f * density).toInt().coerceAtLeast(1),
                    if (isEmpty) Color.parseColor("#334155") else if (useCustomAccent) luminousAccent else Color.parseColor("#A855F7")
                )
            }
            "Bold Sharp Outline" -> GradientDrawable().apply {
                applyCircleGeometry(this)
                setColor(
                    if (isHighlighted) mixColor(Color.parseColor("#FF1E293B"), effectiveRingAccent, 0.35f)
                    else Color.parseColor("#EE0B101B")
                )
                setStroke(
                    (2.2f * density).toInt().coerceAtLeast(1),
                    when {
                        isEmpty -> Color.parseColor("#475569")
                        useCustomAccent -> luminousAccent
                        else -> Color.parseColor("#F8FAFC")
                    }
                )
            }
            "Liquid Chrome / Metallic" -> {
                val chrome = GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(
                        Color.parseColor("#E61E293B"),
                        if (useCustomAccent) mixColor(Color.parseColor("#E664748B"), luminousAccent, 0.28f, alphaOverride = 230)
                        else Color.parseColor("#E664748B"),
                        Color.parseColor("#E6334155"),
                        Color.parseColor("#E61E293B")
                    )
                ).apply {
                    applyCircleGeometry(this)
                    setStroke(
                        (1.5f * density).toInt().coerceAtLeast(1),
                        when {
                            isEmpty -> Color.parseColor("#475569")
                            useCustomAccent -> luminousAccent
                            isHighlighted -> Color.WHITE
                            else -> Color.parseColor("#93C5FD")
                        }
                    )
                }
                val rim = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(
                        if (useCustomAccent) Color.argb(110, r, g, b) else Color.argb(110, 224, 242, 254),
                        Color.TRANSPARENT
                    )
                ).apply { applyCircleGeometry(this) }
                LayerDrawable(arrayOf(chrome, rim))
            }
            "Soft Pastel Pill" -> GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                when {
                    isEmpty -> intArrayOf(Color.parseColor("#FF1E293B"), Color.parseColor("#FF0F172A"))
                    useCustomAccent -> intArrayOf(
                        mixColor(Color.parseColor("#CC312E59"), accentColor, 0.25f, alphaOverride = 204),
                        Color.parseColor("#CC2A2246")
                    )
                    isHighlighted -> intArrayOf(Color.parseColor("#FFC4B5FD"), Color.parseColor("#FF7C3AED"))
                    else -> intArrayOf(
                        Color.parseColor("#CC312E59"),
                        Color.parseColor("#CC3B2E58")
                    )
                }
            ).apply {
                applyCircleGeometry(this)
                setStroke(
                    (1.3f * density).toInt().coerceAtLeast(1),
                    if (isEmpty) Color.parseColor("#475569") else if (useCustomAccent) luminousAccent else Color.parseColor("#DDD6FE")
                )
            }
            "Liquid Glass" -> GradientDrawable().apply {
                applyCircleGeometry(this)
                setColor(
                    when {
                        isHighlighted -> if (useCustomAccent) luminousAccent else Color.argb(135, 255, 255, 255)
                        useCustomAccent -> Color.argb(if (isEmpty) 22 else 46, r, g, b)
                        else -> Color.argb(if (isEmpty) 22 else 46, 255, 255, 255)
                    }
                )
                setStroke(
                    (1.1f * density).toInt().coerceAtLeast(1),
                    if (useCustomAccent) mixColor(Color.WHITE, luminousAccent, 0.65f, alphaOverride = if (isEmpty) 50 else 160)
                    else Color.argb(if (isEmpty) 50 else 145, 255, 255, 255)
                )
            }
            "Cyber Outline" -> GradientDrawable().apply {
                // Only Cyber Outline keeps the rounded-square neon outline (no inner circle ring)
                shape = GradientDrawable.RECTANGLE
                cornerRadius = cornerRadiusDp.coerceAtLeast(10f) * density
                val cyberAccent = if (useCustomAccent) luminousAccent else NEO_GLOW_DEFAULT_CYAN
                setColor(if (isHighlighted) cyberAccent else Color.TRANSPARENT)
                setStroke(
                    (1.8f * density).toInt().coerceAtLeast(1),
                    if (isEmpty) Color.parseColor("#334155") else cyberAccent
                )
            }
            else -> GradientDrawable().apply {
                applyCircleGeometry(this)
                setColor(if (isHighlighted) effectiveRingAccent else Color.argb(42, r, g, b))
                setStroke((1.1f * density).toInt().coerceAtLeast(1), Color.argb(95, r, g, b))
            }
        }

        val rippleColor = ColorStateList.valueOf(
            if (isLightPanelStyle(style)) Color.argb(40, 15, 23, 42) else Color.argb(64, 255, 255, 255)
        )
        return RippleDrawable(rippleColor, baseDrawable, null)
    }

    /**
     * Renders an icon into [imageView], wrapping bare icons ("Neo Glow", "Sapphire Gloss") and
     * "Pure Liquid" icons in a soft luminous Gaussian glow aura drawable, and applying crisp solid
     * vector tinting on all other styles.
     */
    fun applyIconDrawableWithStyle(
        imageView: ImageView,
        iconRes: Int,
        style: String,
        accentColor: Int,
        iconTint: Int,
        density: Float,
        isEmpty: Boolean = false,
        useCustomAccent: Boolean = false
    ) {
        if ((isBareIconStyle(style) || style == "Pure Liquid") && !isEmpty) {
            val base = runCatching {
                AppCompatResources.getDrawable(imageView.context, iconRes)?.mutate()
            }.getOrNull()
            if (base != null) {
                val tinted = base.mutate().apply { setTint(iconTint) }
                val glowColor = when (style) {
                    "Pure Liquid" -> if (useCustomAccent) brightenAccent(accentColor) else Color.argb(135, 15, 23, 42)
                    "Sapphire Gloss" -> if (useCustomAccent) brightenAccent(accentColor) else Color.parseColor("#2563EB")
                    else -> if (useCustomAccent) brightenAccent(accentColor) else NEO_GLOW_DEFAULT_CYAN
                }
                imageView.colorFilter = null
                imageView.imageTintList = null
                imageView.setImageDrawable(NeonGlowIconDrawable(tinted, glowColor, density))
                return
            }
        }
        imageView.imageTintList = null
        imageView.setImageResource(iconRes)
        imageView.setColorFilter(iconTint, PorterDuff.Mode.SRC_IN)
    }

    fun applyPanelOuterGlow(
        panelView: View,
        style: String,
        accentColor: Int,
        density: Float,
        useCustomAccent: Boolean = false
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (style == "Neo Glow") {
                val neonGlow = if (useCustomAccent) brightenAccent(accentColor) else NEO_GLOW_DEFAULT_CYAN
                panelView.outlineAmbientShadowColor = neonGlow
                panelView.outlineSpotShadowColor = neonGlow
                panelView.elevation = 14f * density
            } else {
                panelView.outlineAmbientShadowColor = Color.BLACK
                panelView.outlineSpotShadowColor = Color.BLACK
                panelView.elevation = 10f * density
            }
        }
    }

    fun styleToolbarIconButton(
        button: ImageButton,
        style: String,
        action: SelectionToolbarHelper.ToolbarAction,
        accentColor: Int,
        density: Float,
        isCopyAction: Boolean = false,
        showIconCircles: Boolean = SelectionToolbarHelper.isShowToolbarIconCirclesEnabled(button.context),
        useCustomAccent: Boolean = isApplyCustomAccentColorEnabled(button.context)
    ) {
        // Every button in the Screen Text Copy Toolbar (including Copy) uses the exact same
        // circular/rounded-square background (or bare icon when circles toggle is OFF), size, and tint.
        val rawTint = resolveIconTint(
            style = style,
            accentColor = accentColor,
            isEmpty = false,
            isHighlighted = false,
            defaultTint = Color.WHITE,
            useCustomAccent = useCustomAccent
        )
        val effectiveTint = if (!showIconCircles && !isBareIconStyle(style) &&
            (style == "Chrome Metallic" || (style == "Aurora Crystal" && useCustomAccent && isColorLight(accentColor)))
        ) {
            resolvePanelAccentColor(style, accentColor, useCustomAccent)
        } else {
            rawTint
        }
        applyIconDrawableWithStyle(
            imageView = button,
            iconRes = action.iconRes,
            style = style,
            accentColor = accentColor,
            iconTint = effectiveTint,
            density = density,
            isEmpty = false,
            useCustomAccent = useCustomAccent
        )
        val isSquareOutline = isRoundedSquareOutlineStyle(style)
        button.background = if (!showIconCircles || isBareIconStyle(style)) {
            buildBorderlessRippleDrawable(style)
        } else {
            buildIconBadgeDrawable(
                style = style,
                accentColor = accentColor,
                density = density,
                isEmpty = false,
                isHighlighted = false,
                cornerRadiusDp = if (isSquareOutline) 10f else 16f,
                isCircularRing = !isSquareOutline,
                useCustomAccent = useCustomAccent
            )
        }
    }

    fun styleInlineOverlayContainers(
        context: Context,
        style: String,
        accentColor: Int,
        density: Float,
        controlsPill: LinearLayout,
        statusPill: TextView,
        wordActionBar: LinearLayout,
        wordTranslateBubble: LinearLayout,
        cutoutBar: LinearLayout,
        langDropdown: LinearLayout,
        btnRescan: ImageButton,
        btnClose: LinearLayout,
        tvWordTranslated: TextView,
        etWordBrowserAiQuestion: EditText,
        etCutoutBrowserAiQuestion: EditText,
        utilityButtons: List<ImageButton>
    ) {
        val useCustomAccent = isApplyCustomAccentColorEnabled(context)
        val isLight = isLightPanelStyle(style)
        val darkInk = getDarkAdaptiveColor(accentColor)
        val primaryTextColor = if (isLight) Color.parseColor("#0F172A") else Color.parseColor("#F8FAFC")
        val hintTextColor = if (isLight) Color.parseColor("#64748B") else Color.parseColor("#94A3B8")

        controlsPill.background = buildPanelBackground(style, accentColor, density, cornerRadiusDp = 24f, useCustomAccent = useCustomAccent)
        applyPanelOuterGlow(controlsPill, style, accentColor, density, useCustomAccent = useCustomAccent)
        statusPill.background = buildPanelBackground(style, accentColor, density, cornerRadiusDp = 18f, useCustomAccent = useCustomAccent)
        statusPill.setTextColor(primaryTextColor)
        langDropdown.background = buildPanelBackground(style, accentColor, density, cornerRadiusDp = 14f, useCustomAccent = useCustomAccent)

        val wordToolbarPill = wordActionBar.findViewById<LinearLayout>(R.id.inline_word_toolbar_pill) ?: wordActionBar
        if (wordToolbarPill !== wordActionBar) {
            wordActionBar.background = null
        }
        wordToolbarPill.tag = "word_toolbar_panel_$style"
        wordToolbarPill.background = buildPanelBackground(style, accentColor, density, cornerRadiusDp = 18f, useCustomAccent = useCustomAccent)
        applyPanelOuterGlow(wordToolbarPill, style, accentColor, density, useCustomAccent = useCustomAccent)

        wordTranslateBubble.background = buildPanelBackground(style, accentColor, density, cornerRadiusDp = 16f, useCustomAccent = useCustomAccent)
        tvWordTranslated.setTextColor(primaryTextColor)

        val cutoutToolbarPill = cutoutBar.findViewById<LinearLayout>(R.id.inline_cutout_toolbar_pill) ?: cutoutBar
        if (cutoutToolbarPill !== cutoutBar) {
            cutoutBar.background = null
        }
        cutoutToolbarPill.tag = "cutout_toolbar_panel_$style"
        cutoutToolbarPill.background = buildPanelBackground(style, accentColor, density, cornerRadiusDp = 18f, useCustomAccent = useCustomAccent)
        applyPanelOuterGlow(cutoutToolbarPill, style, accentColor, density, useCustomAccent = useCustomAccent)

        val inputBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 8f * density
            if (isLight) {
                setColor(Color.parseColor("#E2E8F0"))
            } else {
                setColor(Color.parseColor("#1E293B"))
            }
        }
        etWordBrowserAiQuestion.background = inputBg
        etWordBrowserAiQuestion.setTextColor(primaryTextColor)
        etWordBrowserAiQuestion.setHintTextColor(hintTextColor)

        etCutoutBrowserAiQuestion.background = inputBg.constantState?.newDrawable()?.mutate() ?: inputBg
        etCutoutBrowserAiQuestion.setTextColor(primaryTextColor)
        etCutoutBrowserAiQuestion.setHintTextColor(hintTextColor)

        btnRescan.setColorFilter(if (isLight) darkInk else Color.WHITE, PorterDuff.Mode.SRC_IN)
        for (i in 0 until btnClose.childCount) {
            when (val child = btnClose.getChildAt(i)) {
                is ImageView -> child.setColorFilter(if (isLight) darkInk else Color.WHITE, PorterDuff.Mode.SRC_IN)
                is TextView -> child.setTextColor(primaryTextColor)
            }
        }

        val showIconCircles = SelectionToolbarHelper.isShowToolbarIconCirclesEnabled(context)
        val rawUniformTint = resolveIconTint(
            style = style,
            accentColor = accentColor,
            isEmpty = false,
            isHighlighted = false,
            defaultTint = Color.WHITE,
            useCustomAccent = useCustomAccent
        )
        val uniformTint = if (!showIconCircles && !isBareIconStyle(style) &&
            (style == "Chrome Metallic" || (style == "Aurora Crystal" && useCustomAccent && isColorLight(accentColor)))
        ) {
            resolvePanelAccentColor(style, accentColor, useCustomAccent)
        } else {
            rawUniformTint
        }
        val isSquareOutline = isRoundedSquareOutlineStyle(style)
        val btnSizeDp = (getIconCircleSizeDp(context).toFloat() * getShortcutIconPresetScale(context))
            .coerceIn(26f, 30f)
        val btnSizePx = (btnSizeDp * density).toInt()
        val btnPadPx = ((btnSizeDp * 0.14f) * density).toInt().coerceIn((3 * density).toInt(), (4.5f * density).toInt())
        val btnMarginPx = 0
        utilityButtons.forEach { btn ->
            btn.scaleType = ImageView.ScaleType.FIT_CENTER
            btn.setPadding(btnPadPx, btnPadPx, btnPadPx, btnPadPx)
            (btn.layoutParams as? LinearLayout.LayoutParams)?.apply {
                width = btnSizePx
                height = btnSizePx
                setMargins(btnMarginPx, 0, btnMarginPx, 0)
            }
            applyCurrentDrawableWithStyle(
                imageView = btn,
                style = style,
                accentColor = accentColor,
                iconTint = uniformTint,
                density = density,
                useCustomAccent = useCustomAccent
            )
            btn.background = if (!showIconCircles || isBareIconStyle(style)) {
                buildBorderlessRippleDrawable(style)
            } else {
                buildIconBadgeDrawable(
                    style = style,
                    accentColor = accentColor,
                    density = density,
                    isEmpty = false,
                    isHighlighted = false,
                    cornerRadiusDp = if (isSquareOutline) 10f else 16f,
                    isCircularRing = !isSquareOutline,
                    useCustomAccent = useCustomAccent
                )
            }
        }
    }

    private fun applyCurrentDrawableWithStyle(
        imageView: ImageView,
        style: String,
        accentColor: Int,
        iconTint: Int,
        density: Float,
        useCustomAccent: Boolean = false
    ) {
        val current = imageView.drawable
        if ((isBareIconStyle(style) || style == "Pure Liquid") && current != null && current !is NeonGlowIconDrawable) {
            val tinted = current.mutate().apply { setTint(iconTint) }
            val glowColor = when (style) {
                "Pure Liquid" -> if (useCustomAccent) brightenAccent(accentColor) else Color.argb(135, 15, 23, 42)
                "Sapphire Gloss" -> if (useCustomAccent) brightenAccent(accentColor) else Color.parseColor("#2563EB")
                else -> if (useCustomAccent) brightenAccent(accentColor) else NEO_GLOW_DEFAULT_CYAN
            }
            imageView.colorFilter = null
            imageView.imageTintList = null
            imageView.setImageDrawable(NeonGlowIconDrawable(tinted, glowColor, density))
            return
        }
        imageView.imageTintList = null
        imageView.setColorFilter(iconTint, PorterDuff.Mode.SRC_IN)
    }

    /**
     * Draws an icon vector with a soft luminous Gaussian neon glow halo underneath,
     * with no enclosing circle or rectangle container.
     */
    private class NeonGlowIconDrawable(
        private val iconDrawable: Drawable,
        private val glowColor: Int,
        private val density: Float
    ) : Drawable() {

        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            isFilterBitmap = true
        }
        private var cachedAlphaBitmap: Bitmap? = null
        private var cachedGlowColor: Int = Color.TRANSPARENT
        private var cachedW: Int = 0
        private var cachedH: Int = 0
        private val offsetXY = IntArray(2)

        private fun ensureGlowBitmap(w: Int, h: Int) {
            if (w <= 0 || h <= 0) return
            if (cachedAlphaBitmap != null && cachedW == w && cachedH == h && cachedGlowColor == glowColor) {
                return
            }
            cachedAlphaBitmap?.recycle()
            cachedAlphaBitmap = null
            val raw = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(raw)
            val copy = iconDrawable.constantState?.newDrawable()?.mutate() ?: iconDrawable
            copy.setBounds(0, 0, w, h)
            copy.setTint(Color.WHITE)
            copy.draw(c)
            val blurPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                maskFilter = BlurMaskFilter((4.5f * density).coerceAtLeast(2f), BlurMaskFilter.Blur.NORMAL)
            }
            cachedAlphaBitmap = runCatching { raw.extractAlpha(blurPaint, offsetXY) }.getOrNull()
            raw.recycle()
            cachedW = w
            cachedH = h
            cachedGlowColor = glowColor
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.isEmpty) return
            ensureGlowBitmap(b.width(), b.height())
            cachedAlphaBitmap?.let { glowBmp ->
                glowPaint.color = glowColor
                glowPaint.alpha = 205
                canvas.drawBitmap(
                    glowBmp,
                    (b.left + offsetXY[0]).toFloat(),
                    (b.top + offsetXY[1]).toFloat(),
                    glowPaint
                )
            }
            iconDrawable.setBounds(b)
            iconDrawable.draw(canvas)
        }

        override fun setAlpha(alpha: Int) {
            iconDrawable.alpha = alpha
            glowPaint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            iconDrawable.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        override fun onBoundsChange(bounds: Rect) {
            super.onBoundsChange(bounds)
            iconDrawable.setBounds(bounds)
        }

        override fun getIntrinsicWidth(): Int = iconDrawable.intrinsicWidth
        override fun getIntrinsicHeight(): Int = iconDrawable.intrinsicHeight
    }

    private fun mixColor(c1: Int, c2: Int, ratio: Float, alphaOverride: Int? = null): Int {
        val t = ratio.coerceIn(0f, 1f)
        val a = alphaOverride ?: (Color.alpha(c1) + ((Color.alpha(c2) - Color.alpha(c1)) * t)).toInt().coerceIn(0, 255)
        val r = (Color.red(c1) + ((Color.red(c2) - Color.red(c1)) * t)).toInt().coerceIn(0, 255)
        val g = (Color.green(c1) + ((Color.green(c2) - Color.green(c1)) * t)).toInt().coerceIn(0, 255)
        val b = (Color.blue(c1) + ((Color.blue(c2) - Color.blue(c1)) * t)).toInt().coerceIn(0, 255)
        return Color.argb(a, r, g, b)
    }

    private fun brightenAccent(accentColor: Int, minValue: Float = 0.78f): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(accentColor, hsv)
        if (hsv[1] > 0.08f) {
            hsv[1] = hsv[1].coerceAtLeast(0.45f)
        }
        hsv[2] = hsv[2].coerceAtLeast(minValue)
        return Color.HSVToColor(255, hsv)
    }

    private fun isColorLight(color: Int): Boolean {
        val luminance = (0.299 * Color.red(color) +
            0.587 * Color.green(color) +
            0.114 * Color.blue(color)) / 255.0
        return luminance > 0.68
    }
}
