package com.shilapi.xcertplay.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.material3.OutlinedButton as M3OutlinedButton
import androidx.compose.material3.Button as M3Button
import androidx.compose.material3.TextButton as M3TextButton

/**
 * The shapes both surfaces are built from.
 *
 * One language, used everywhere: a card is a surface colour with a 1 dp border and a 12 dp corner,
 * and **never a shadow** — a shadow is an extra off-screen pass on a GPU that is already decoding
 * the phone's picture. Separation comes from the hairline and from spacing, not from elevation.
 */

/** A bordered panel. The only container on either page. */
@Composable
internal fun HiCarCard(
    modifier: Modifier = Modifier,
    padding: Dp = UiSpace.group,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(UiSize.radius),
        border = BorderStroke(UiSize.border, hiCarColors.border),
    ) {
        Column(modifier = Modifier.padding(padding), content = content)
    }
}

/** A title over a group of rows, in the label style every small heading uses. */
@Composable
internal fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * A titled row with a control at the end.
 *
 * The explanation is one or two lines by convention: a settings page that needs a paragraph per row
 * is a page the driver scrolls while driving.
 */
@Composable
internal fun SettingRow(
    title: String,
    detail: String,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = UiSpace.group, vertical = UiSpace.tight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(UiSpace.group),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (detail.isNotEmpty()) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        trailing()
    }
}

/** The switch rows: connection, display and diagnostics all use this one. */
@Composable
internal fun SettingSwitch(
    title: String,
    detail: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    SettingRow(title = title, detail = detail, modifier = modifier) {
        HiCarSwitch(checked = checked, onChange = onChange, enabled = enabled)
    }
}

/**
 * The switch itself, at the proportions the design was drawn with: a 44 × 26 track and a 20 dp knob.
 *
 * Material's switch is 52 × 32 and reserves a 48 dp square; on a 523 dp page that is 6 dp of text
 * width lost in every row of a two-line description, and it reads heavier than the rest of this
 * page. The touch target here is still 52 × 44, so nothing gets harder to press in a car.
 *
 * The knob moves rather than the track filling in from the left, because a switch that grows looks
 * like a progress bar for a moment — the one thing a setting must not look like.
 */
@Composable
internal fun HiCarSwitch(
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val track by animateColorAsState(
        targetValue = if (checked) hiCarColors.primaryLine else hiCarColors.border,
        label = "switch track",
    )
    val knob by animateColorAsState(
        targetValue = if (checked) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
        label = "switch knob",
    )
    val slide by animateFloatAsState(targetValue = if (checked) 1f else 0f, label = "switch slide")
    Box(
        modifier = modifier
            .size(width = 52.dp, height = 44.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(width = 44.dp, height = 26.dp)
                .clip(RoundedCornerShape(percent = 50))
                .background(track),
        ) {
            Box(
                modifier = Modifier
                    .padding(start = 3.dp, top = 3.dp)
                    // The lambda overload reads the animation during layout only: the switch moves
                    // without recomposing this row on every frame.
                    .offset { IntOffset((18.dp * slide).roundToPx(), 0) }
                    .size(20.dp)
                    .background(knob, CircleShape),
            )
        }
    }
}

/**
 * The hairline between two rows of one card.
 *
 * Full width rather than inset: the design drew it as a seam between two halves of the same card,
 * and an inset line reads as a third, floating element at this height.
 */
@Composable
internal fun CardDivider(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(UiSize.border)
            .background(hiCarColors.border),
    )
}

/**
 * Mutually exclusive choices in one row.
 *
 * Used where the design used to print three radio rows with a paragraph each: on a 523 dp window
 * that costs a third of the pane, and the explanation of the option that is *not* chosen is rarely
 * the one being read.
 */
@Composable
internal fun <T> SegmentedRow(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(UiSpace.row)) {
        for ((value, label) in options) {
            ChipButton(text = label, selected = value == selected, onClick = { onSelect(value) })
        }
    }
}

/** One option of a [SegmentedRow], and the only chip style the app has. */
@Composable
internal fun ChipButton(text: String, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.clickable(onClick = onClick),
        shape = RoundedCornerShape(UiSize.radiusSmall),
        color = if (selected) hiCarColors.weak else scheme.surface,
        border = BorderStroke(
            UiSize.border,
            if (selected) hiCarColors.primaryLine else hiCarColors.border,
        ),
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = UiSpace.tight, vertical = UiSpace.snug),
            style = MaterialTheme.typography.bodyMedium,
            color = if (selected) hiCarColors.primaryLine else scheme.onSurfaceVariant,
        )
    }
}

/**
 * A short status label with a dot in front.
 *
 * The dot carries the state and the words name it: colour alone is not a message for somebody who
 * cannot tell green from amber, and the words alone are slower to read at a glance.
 */
@Composable
internal fun StatusPill(text: String, dot: Color, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(UiSize.radiusSmall),
        color = hiCarColors.surface2,
        border = BorderStroke(UiSize.border, hiCarColors.border),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = UiSpace.tight, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(UiSpace.snug),
        ) {
            Box(modifier = Modifier.size(8.dp).background(dot, CircleShape))
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

/** A monospaced line of evidence: a log line, a report notice, an address. */
@Composable
internal fun MonoLine(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
) {
    Text(
        text,
        modifier = modifier,
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
        color = if (color == Color.Unspecified) MaterialTheme.colorScheme.onSurfaceVariant else color,
    )
}

/**
 * The three button shapes this app uses, named like the Material ones so a call site does not read
 * differently: 12 dp corners instead of a pill, and text buttons in the lighter accent so they stay
 * legible on the dark palette.
 */
@Composable
internal fun Button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    M3Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = RoundedCornerShape(UiSize.radiusSmall),
        content = content,
    )
}

@Composable
internal fun OutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    M3OutlinedButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = RoundedCornerShape(UiSize.radiusSmall),
        border = BorderStroke(UiSize.border, hiCarColors.primaryLine),
        content = content,
    )
}

@Composable
internal fun TextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    M3TextButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = RoundedCornerShape(UiSize.radiusSmall),
        colors = ButtonDefaults.textButtonColors(contentColor = hiCarColors.primaryLine),
        content = content,
    )
}
