package com.shilapi.xcertplay.ui

import androidx.compose.ui.unit.dp

/**
 * The spacing both screens share.
 *
 * Before this, every gap was a number written at its use site — thirty of them across two files,
 * ten different values, no way to tell "8" that separates rows from "8" that pads a chip. The names
 * below say what the gap is for, so a future restyle changes one file instead of hunting for
 * literals. Values are the ones the screens were drawn with, not new ones: this is a rename, not a
 * redesign.
 *
 * A real spacing scale (4/8/12/16/24) is deliberately *not* imposed yet. That belongs to the visual
 * pass, where it can be judged on the head unit; imposing it now would change the layout of screens
 * nobody is looking at.
 */
internal object UiSpace {
    /** A divider, or the gap that stands in for one. */
    val hairline = 1.dp

    /** Between a value and its unit, where a line break would read wrong. */
    val snug = 2.dp

    /** Inside a control: icon to label, padding of a small chip. */
    val tight = 4.dp

    /** Inside the floating controls drawn over the picture. */
    val overlay = 6.dp

    /** Between rows of controls that belong to the same group. */
    val row = 8.dp

    /** Between entries of the settings list. */
    val group = 10.dp

    /** Between sections, and between the rows of a section header. */
    val section = 12.dp

    /** Above a block that starts a new thought, and the settings header's vertical padding. */
    val block = 16.dp

    /** From the screen edge, and between sections on the connection page. */
    val screen = 20.dp
}

/** Fixed sizes that are not spacing. */
internal object UiSize {
    /** Edge length of the pairing QR code. */
    val qr = 150.dp
}
