package com.shilapi.xcertplay

import android.content.Context

/**
 * Whether the session page keeps its status pill and control bar on screen.
 *
 * The phone's picture and this unit's window have almost the same shape (1920×942 against
 * 1066×523), so the picture fills the window and every overlay pixel sits on top of something the
 * phone is showing. The overlay is therefore **off by default**: the driver gets the picture, and
 * calls the controls out when they are needed.
 *
 * This is a preference rather than a per-session decision because a unit that is used one way should
 * not have to be told again on every connection.
 */
object HiCarOverlaySettings {
    private const val PREFERENCES = "hicar-overlay"
    private const val KEY_ALWAYS_SHOW = "always_show"
    private const val KEY_EDGE = "edge"

    /** False unless the driver asked for it; see the class comment for why that is the default. */
    fun alwaysShow(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getBoolean(KEY_ALWAYS_SHOW, false)

    fun save(context: Context, alwaysShow: Boolean) {
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ALWAYS_SHOW, alwaysShow)
            .apply()
    }

    /**
     * Whether the bottom strip may be borrowed to call a hidden overlay out.
     *
     * True by default: it is the only door to Stop and 设置 once the overlay is hidden, and taking a
     * strip of the phone's own gesture area away is the price of that door. A driver who would
     * rather keep every pixel for the phone can close it — [HiCarOverlayPolicy] then keeps the
     * overlay on screen instead, because "hidden with no way in" is not a state to offer.
     */
    fun edgeEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getBoolean(KEY_EDGE, true)

    fun saveEdge(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_EDGE, enabled)
            .apply()
    }
}

/**
 * What the two overlay switches add up to.
 *
 * They cannot be chosen independently: the bottom strip is the only way to reach Stop and 设置 once
 * the overlay is hidden, so an overlay that is hidden while the strip belongs to the phone would
 * leave a running session with no controls at all. Keeping the rule here — rather than in each
 * callback — is what stops the two preferences from drifting into that state after a reinstall, an
 * import, or a setting written by an older build.
 */
object HiCarOverlayPolicy {
    /** Whether the overlay is drawn for the whole session. */
    fun pinned(alwaysShow: Boolean, edgeEnabled: Boolean): Boolean = alwaysShow || !edgeEnabled
}

/**
 * The strip along the window's bottom edge that calls a hidden overlay out.
 *
 * Geometry, not preference: the same numbers are needed by the touch mapping that must *not*
 * forward this strip to the phone, and by the settings page that has to describe it in words.
 *
 * "The bottom edge" is the window's bottom, after the system-bar insets — not the physical bottom
 * of the panel. In 状态栏+导航栏 mode the strip therefore sits above the navigation bar. The
 * picture fills the window, so the strip also covers the phone's own gesture area: that is exactly
 * why it is withheld from the phone instead of being passed through.
 */
object HiCarOverlayEdge {
    /**
     * Height of the strip in dp.
     *
     * 1 dp = 1.8 px here (288 dpi), so 28 dp ≈ 50 px ≈ 7 mm. It is narrow vertically but runs the
     * full width, which is what makes it easy to hit; [stripPx] keeps it from eating a short view.
     */
    const val HEIGHT_DP = 28

    /** The strip's height in pixels, never more than a quarter of the view it sits in. */
    fun stripPx(density: Float, heightPx: Int): Int {
        if (density <= 0f || heightPx <= 0) return 0
        val wanted = (HEIGHT_DP * density).toInt()
        return wanted.coerceAtMost(heightPx / 4).coerceAtLeast(0)
    }

    /** Whether a touch at [y] belongs to the strip rather than to the picture. */
    fun hits(y: Float, heightPx: Int, stripPx: Int): Boolean =
        stripPx > 0 && heightPx > 0 && y >= heightPx - stripPx
}
