package com.shilapi.xcertplay.ui

import androidx.compose.ui.unit.dp

/**
 * The spacing scale both surfaces share.
 *
 * The values are a 4/8/12/16/24 ladder, which is what the design was drawn with: on a 523 dp tall
 * window every dp is a fifth of a line, so uneven gaps read as noise. Before this the numbers were
 * whatever each call site needed.
 */
internal object UiSpace {
    /** A divider, or the gap that stands in for one. */
    val hairline = 1.dp

    /** Between a value and its unit, and inside a tight chip. */
    val snug = 4.dp

    /** Between rows of controls that belong to the same group. */
    val row = 8.dp

    /** Between entries of a list, and the padding inside a card row. */
    val tight = 12.dp

    /** Between blocks that belong to the same section. */
    val group = 16.dp

    /** Between sections. */
    val section = 24.dp

    /** Above a block that starts a new thought. */
    val block = 20.dp

    /** From the screen edge, and the vertical padding of a page. */
    val screen = 24.dp

    /** Padding of the floating chrome drawn over the picture. */
    val overlay = 8.dp
}

/** Fixed sizes and corners that are not spacing. */
internal object UiSize {
    /** Edge length of the pairing QR code. */
    val qr = 150.dp

    /** Corner of a card or a field. */
    val radius = 12.dp

    /** Small corner: chips, pills, the status dot's capsule. */
    val radiusSmall = 8.dp

    /** Height of the control strip drawn over the picture. */
    val controlBar = 44.dp

    /** Height of the status pill on the session page. */
    val pill = 32.dp

    /** Square icon button on the session page. */
    val iconButton = 44.dp

    /** Width of the settings rail. */
    val rail = 200.dp

    /** The stroke that separates cards, instead of a shadow. */
    val border = 1.dp
}
