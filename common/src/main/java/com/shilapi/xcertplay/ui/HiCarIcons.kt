package com.shilapi.xcertplay.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * The handful of icons the chrome needs, as vectors.
 *
 * Drawn here rather than pulled from `material-icons-extended`: that artifact is several megabytes
 * for six glyphs a car shows at 18 dp. Coordinates come from the prototype, on the same 24×24 grid,
 * so a change there can be carried over by copying the path.
 *
 * The stroke is white and the call site tints: `Icon(tint = …)` re-colours the whole vector, which
 * keeps one drawing usable on the black scrim and on the settings page.
 */
internal object HiCarIcons {
    val settings: ImageVector by lazy {
        stroked(
            "settings",
            1.8f,
            // Two slider tracks with a knob each — the same idea as a gear, without the teeth that
            // turn to mush at 18 dp.
            "M4 8h6M14 8h6M4 16h10M18 16h2",
            "M12 8m-2 0a2 2 0 1 0 4 0a2 2 0 1 0 -4 0",
            "M16 16m-2 0a2 2 0 1 0 4 0a2 2 0 1 0 -4 0",
        )
    }

    val stop: ImageVector by lazy {
        stroked("stop", 2f, "M7 7h10v10h-10z")
    }

    val back: ImageVector by lazy {
        stroked("back", 2.2f, "M15 5l-7 7 7 7")
    }

    val home: ImageVector by lazy {
        stroked("home", 2f, "M4 11l8-7 8 7v8a1 1 0 0 1-1 1h-5v-6h-4v6H5a1 1 0 0 1-1-1z")
    }

    val mic: ImageVector by lazy {
        stroked("mic", 2f, "M12 3a3 3 0 0 1 3 3v6a3 3 0 0 1-6 0V6a3 3 0 0 1 3-3", "M5 11a7 7 0 0 0 14 0", "M12 18v3")
    }

    val log: ImageVector by lazy {
        stroked("log", 2f, "M4 7h16M4 12h16M4 17h10")
    }

    val qr: ImageVector by lazy {
        stroked(
            "qr",
            1.8f,
            "M3 3h6v6H3zM15 3h6v6h-6zM3 15h6v6H3z",
            "M15 15h2v2h-2zM20 15v2M15 20h2M20 19v2",
        )
    }

    val close: ImageVector by lazy {
        stroked("close", 2f, "M6 6l12 12M18 6L6 18")
    }

    private fun stroked(name: String, width: Float, vararg paths: String): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            for (path in paths) {
                addPath(
                    pathData = addPathNodes(path),
                    fill = null,
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = width,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()
}
