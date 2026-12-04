package com.shilapi.xcertplay.hicar

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The picture geometry a session runs at.
 *
 * Two sizes matter and they are not the same thing:
 *
 * - **offered** — what this receiver tells the phone it can show, in `his_video_formats`. It is
 *   chosen once per session from the area the picture will actually occupy — the panel minus the
 *   status and navigation bars the chosen display mode leaves visible — and 1080p is the ceiling.
 *   Because that area is not necessarily 16:9, the offer follows its shape rather than a fixed step;
 *   a phone that honours it sends a picture that fills the window exactly.
 * - **actual** — what the phone really encodes. It arrives in the decoder's output format and is
 *   authoritative: a phone is free to ignore the offer and send its own shape (many send the
 *   handset's aspect with letterboxing). The window ratio and the touch mapping both follow this
 *   one, which is what makes the picture adaptive rather than stretched.
 *
 * Touch coordinates and `TextureView` pixels are both expressed in the **actual** size, so the only
 * conversion needed is a straight scale between the view and [HiCarDisplaySize]; there are no
 * letterbox offsets to subtract because the window is laid out at the picture's own ratio.
 */
data class HiCarDisplaySize(val width: Int, val height: Int) {    init {
        require(width > 0 && height > 0) { "display size" }
    }

    val aspect: Float get() = width.toFloat() / height.toFloat()

    companion object {
        const val FULL_HD_WIDTH = 1920
        const val FULL_HD_HEIGHT = 1080

        val FULL_HD = HiCarDisplaySize(FULL_HD_WIDTH, FULL_HD_HEIGHT)

        /**
         * The size every build before 1080p support used.
         *
         * Kept as the last step of [best] and as the default of a sink built without a screen, so a
         * device that reports nothing still lands on a geometry this protocol has been proven at.
         */
        val BASE = HiCarDisplaySize(800, 480)

        /** How far two aspect ratios may differ before they count as different shapes (1%). */
        private const val SHAPE_TOLERANCE = 0.01

        /** 16:9 descending, so the offer is the largest one the screen can really show. */
        private val STEPS = listOf(
            FULL_HD,
            HiCarDisplaySize(1600, 900),
            HiCarDisplaySize(1280, 720),
            HiCarDisplaySize(960, 540),
            BASE,
        )

        /**
         * The largest step that fits [screenWidth]×[screenHeight], or [BASE] when none does.
         *
         * Judged against the screen rather than the window: the window is laid out from this ratio
         * afterwards, so a screen with a smaller inset still shows the full picture.
         */
        fun best(screenWidth: Int, screenHeight: Int): HiCarDisplaySize =
            STEPS.firstOrNull { it.width <= screenWidth && it.height <= screenHeight } ?: BASE

        /**
         * The area itself, scaled down to fit [maxWidth]×[maxHeight] while keeping its shape.
         *
         * Used when the display mode leaves a status or navigation bar on screen: the area that is
         * really available is not 16:9 any more, and offering a 16:9 step would make the phone encode
         * a picture that has to be letterboxed back into a slightly different rectangle. A phone that
         * honours this offer sends exactly the window's shape, so nothing is wasted on black bars.
         *
         * Dimensions are rounded down to even numbers because H.264 encoders reject an odd width or
         * height, and clamped so a degenerate inset (a bar taller than the screen) still yields a
         * usable size rather than an exception.
         */
        fun fitTo(width: Int, height: Int, maxWidth: Int, maxHeight: Int): HiCarDisplaySize {
            if (width <= 0 || height <= 0 || maxWidth <= 0 || maxHeight <= 0) return BASE
            val limit = minOf(
                1.0,
                maxWidth.toDouble() / width,
                maxHeight.toDouble() / height,
            )
            val scaledWidth = (width * limit).toInt().coerceAtLeast(2) and 1.inv()
            val scaledHeight = (height * limit).toInt().coerceAtLeast(2) and 1.inv()
            return HiCarDisplaySize(scaledWidth, scaledHeight)
        }

        /**
         * The panel-pixel rectangle a canvas of [canvasWidth]×[canvasHeight] really covers.
         *
         * A ROM reports a smaller canvas than the panel for two opposite reasons, and they need
         * opposite answers:
         *
         * - **the same shape, fewer pixels** (1600×900 for a 1920×1080 panel): everything is drawn
         *   small and upscaled, so the offer keeps the panel's pixels and `declaredDpi` cancels the
         *   scale — that is where the sharpness comes from;
         * - **a different shape** (1920×990 for 1920×1080: the car keeps its own status strip): the
         *   pixels per dp are already right and the window is simply 90 px shorter. Offering the
         *   panel's 1080 height here makes the phone encode a 16:9 picture that this 1.94 window then
         *   has to letterbox — black bars down both sides, reported from the car on 2026-12-04.
         *
         * The shape tells them apart: within [SHAPE_TOLERANCE] it is the first case. Otherwise the
         * canvas keeps its own shape, widened to the panel's scale so nothing is thrown away.
         */
        fun ofCanvas(canvasWidth: Int, canvasHeight: Int, panel: HiCarDisplaySize): HiCarDisplaySize {
            if (canvasWidth <= 0 || canvasHeight <= 0) return panel
            val canvasAspect = canvasWidth.toDouble() / canvasHeight
            val panelAspect = panel.aspect.toDouble()
            if (abs(canvasAspect - panelAspect) <= panelAspect * SHAPE_TOLERANCE) return panel
            val scale = panel.width.toDouble() / canvasWidth
            val width = ((canvasWidth * scale).roundToInt()).coerceIn(2, panel.width) and 1.inv()
            val height = ((canvasHeight * scale).roundToInt()).coerceIn(2, panel.height) and 1.inv()
            return HiCarDisplaySize(width, height)
        }

        /**
         * The rectangle the picture may fill, and a word on where the number came from.
         *
         * [source] is only for the diagnostic line, but it is part of the answer on purpose: a log
         * that says `1920×942 from box 1920×942` can be believed, and one that says
         * `1920×990 from displayMetrics 1920×990 (no insets yet)` tells the next reader to look at
         * layout timing rather than at the phone.
         */
        data class Area(val size: HiCarDisplaySize, val source: String)

        /**
         * Decides what to offer, from what the window reported.
         *
         * Three sources, in order of trust:
         *
         * 1. **the measured box** — literally the rectangle the picture is drawn in, insets already
         *    taken out. It is distrusted in exactly one case: it claims the whole panel, this mode
         *    keeps a bar on screen, and no inset was ever readable. That means the layout ran before
         *    the window reported its insets, so the content was padded by nothing.
         * 2. **the panel minus the bars this mode leaves visible** — the same number as (1), computed.
         * 3. **`displayMetrics`** — used only when no inset was ever readable. On the head unit this
         *    was written for, that is 1920×990 of a 1920×1080 panel, because the car keeps a strip.
         *
         * Both fallbacks go through [ofCanvas], so a canvas that is the panel drawn smaller still
         * becomes the panel's pixels.
         */
        fun contentArea(
            panel: HiCarDisplaySize,
            canvas: HiCarDisplaySize,
            boxWidth: Int,
            boxHeight: Int,
            insetHorizontal: Int,
            insetVertical: Int,
            insetsKnown: Boolean,
            barsWanted: Boolean,
        ): Area {
            val boxKnown = boxWidth > 0 && boxHeight > 0
            val boxFillsPanel = boxWidth >= panel.width && boxHeight >= panel.height
            if (boxKnown && !(barsWanted && boxFillsPanel && !insetsKnown)) {
                return Area(ofCanvas(boxWidth, boxHeight, panel), "box ${boxWidth}×$boxHeight")
            }
            val base = if (insetsKnown || canvas.width <= 0 || canvas.height <= 0) panel else canvas
            // An inset nobody could read is not an inset of zero; only subtract what was measured.
            val horizontal = if (insetsKnown) insetHorizontal else 0
            val vertical = if (insetsKnown) insetVertical else 0
            val source = if (insetsKnown) {
                "panel minus ${insetHorizontal}×$insetVertical"
            } else {
                "displayMetrics ${base.width}×${base.height} (no insets yet)"
            }
            return Area(
                ofCanvas(
                    (base.width - horizontal).coerceAtLeast(2),
                    (base.height - vertical).coerceAtLeast(2),
                    panel,
                ),
                source,
            )
        }

        /**
         * The density that keeps this receiver's own UI the size the car's menus are.
         *
         * The old rule here was `160 × width / 800`, which pinned every layout to 800 dp wide — the
         * size of the first geometry this protocol was proven at. On a 12.8-inch 1080p head unit that
         * is 2.4 px per dp, so every icon and card came back up to three times the size of the car's
         * own controls, and the phone drew them for a screen it thought was 800 dp across
         * (2026-11-28, on the cable).
         *
         * [HiCarScreenSpec.declaredDpi] replaces it; this is only the fallback for a caller that has no
         * screen metrics at all.
         */
        fun densityFor(width: Int): Int = (160L * width / BASE.width).toInt().coerceIn(160, 640)
    }
}

/**
 * What this head unit's screen actually is, as three numbers that disagree with each other.
 *
 * On the car this was written for, `resources.displayMetrics` answers 1600 wide at 240 dpi while
 * `getRealMetrics` answers 1920×1080: the ROM lays every app out on a smaller canvas and scales the
 * result up 1.2×. A phone told "1920 px at 240 dpi" would draw its controls for a 1280 dp screen and
 * the car would then shrink them by that same 1.2 — smaller than its own menus. [declaredDpi] takes
 * both numbers so the two scales cancel instead of compounding.
 */
data class HiCarScreenSpec(
    /** The panel's real pixels, from `getRealMetrics`. */
    val panelWidth: Int,
    val panelHeight: Int,
    /** The canvas the ROM lays apps out on, from `resources.displayMetrics`. */
    val logicalWidth: Int,
    /** `resources.displayMetrics.densityDpi`, which belongs to [logicalWidth], not to the panel. */
    val densityDpi: Int,
) {
    /**
     * The dpi to declare, for [canvas] and the driver's own [scale] (1.0 = the size of the car's
     * menus, 0.8 = everything 80% as large).
     *
     * Two corrections, both of them ratios of things the ROM does behind the app's back:
     *
     * 1. the panel is wider than the logical canvas, so the whole layout is being upscaled — the
     *    phone's controls have to be *larger* in dp by that factor, which [apparentDpi] does;
     * 2. if the canvas we offer the phone is smaller than the panel, the picture is upscaled on
     *    screen as well, so the declared dpi comes back down by the same factor and cancels.
     *
     * Clamped to a range a phone will believe: below ~120 the whole HiCar UI is unusably small, above
     * 640 it is a wall of 6-point text.
     */
    fun declaredDpi(canvas: HiCarDisplaySize, scale: Float = 1f): Int {
        if (panelWidth <= 0 || panelHeight <= 0 || logicalWidth <= 0 || densityDpi <= 0) {
            return HiCarDisplaySize.densityFor(canvas.width)
        }
        val apparentDpi = densityDpi.toDouble() * panelWidth / logicalWidth
        val pictureScale = minOf(
            panelWidth.toDouble() / canvas.width,
            panelHeight.toDouble() / canvas.height,
        )
        val wanted = scale.coerceIn(MIN_INTERFACE_SCALE, MAX_INTERFACE_SCALE).toDouble()
        // Rounded, not truncated: 288 / 0.8 is 359.99 in binary and a truncating cast turns a
        // driver asking for 80% into 81%.
        return (apparentDpi / pictureScale.coerceAtLeast(0.1) / wanted)
            .roundToInt()
            .coerceIn(MIN_DECLARED_DPI, MAX_DECLARED_DPI)
    }

    private companion object {
        const val MIN_DECLARED_DPI = 120
        const val MAX_DECLARED_DPI = 640

        /** What the settings page offers: 65% of the car's own size up to 130%. */
        const val MIN_INTERFACE_SCALE = 0.65f
        const val MAX_INTERFACE_SCALE = 1.3f
    }
}

/**
 * The geometry this session announces: the canvas to encode and the density to lay it out at.
 *
 * Both have to travel together — `his_video_formats` carries `dpi`/`scr-w`/`scr-h`, and the DMSDP
 * display service carries the same numbers as `4001`/`1009`/`1010`. Announcing the canvas in one place
 * and something else in the other is what made the phone compose an 800×480 desktop to be upscaled
 * into a 1920×942 picture (see docs/HICAR_UI.md).
 */
data class HiCarDisplayGeometry(val size: HiCarDisplaySize, val dpi: Int) {
    /** The DMSDP `4001` property: Android's density factor, not the ppi. */
    val density: Double get() = dpi / 160.0

    init {
        require(dpi > 0) { "display dpi" }
    }

    companion object {
        val DEFAULT = HiCarDisplayGeometry(
            HiCarDisplaySize.BASE,
            HiCarDisplaySize.densityFor(HiCarDisplaySize.BASE.width),
        )
    }
}
