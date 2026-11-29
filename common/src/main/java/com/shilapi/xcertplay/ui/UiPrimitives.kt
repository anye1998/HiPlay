package com.shilapi.xcertplay.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily

/** A heading with a rule under it: the sections have no cards, so the rule is what separates them. */
@Composable
internal fun Section(title: String) {
    Column(modifier = Modifier.fillMaxWidth().padding(top = UiSpace.row)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = UiSpace.tight)
                .height(UiSpace.hairline)
                .background(MaterialTheme.colorScheme.outlineVariant),
        )
    }
}

/** Monospaced text for the values a report has to quote verbatim. */
@Composable
internal fun MonoLine(text: String, color: Color = Color.Unspecified) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
        color = color,
    )
}
