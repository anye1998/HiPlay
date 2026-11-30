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
