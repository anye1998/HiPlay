package com.shilapi.xcertplay

import android.content.Context

/**
 * The two switches that decide what is drawn over the phone's picture.
 *
 * The phone's picture and this unit's window have almost the same shape (1920×942 against
 * 1066×523), so the picture fills the window and every overlay pixel sits on top of something the
 * phone is showing. Both switches are therefore **independent, and set before the phone connects**:
 *
 * - `alwaysShow` — draw the status pill and control bar for the whole session (default off);
 * - `edge` — borrow the window's bottom 28 dp to call a hidden overlay out (default on).
 *
 * Independence is deliberate: this is a head-unit setting, not a per-session decision, and a driver
 * who has finished tuning the unit may want neither. With both off the picture has no controls at
 * all, and the system Back key is the way out — it finishes the activity, and `onDestroy` closes the
 * receiver with it. That trade-off is written next to the switches rather than enforced here.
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
     * True by default: with the overlay hidden it is the way to Stop and 设置, and taking a strip of
     * the phone's own gesture area is the price of that door. Turning it off returns those 28 dp to
     * the phone, which is what a driver who needs the phone's own bottom edge there wants — nothing
     * else is forced on, because the two switches are not tied together.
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
