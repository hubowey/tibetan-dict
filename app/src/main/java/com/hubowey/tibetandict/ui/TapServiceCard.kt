package com.hubowey.tibetandict.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hubowey.tibetandict.R
import com.hubowey.tibetandict.ui.theme.expressiveFade
import com.hubowey.tibetandict.ui.theme.expressiveMorphShape

/** Segment for enabling live cursor lookup inside the settings grouped card. */
@Composable
fun TapServiceSection(enabled: Boolean, onOpenSettings: () -> Unit) {
    val motion = MaterialTheme.motionScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SegmentIcon(
            icon = Icons.Filled.TouchApp,
            shape = expressiveMorphShape(enabled, "tap-icon-shape"),
            tint = MaterialTheme.colorScheme.onTertiaryContainer,
            container = MaterialTheme.colorScheme.tertiaryContainer
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.tap_settings_title),
                style = MaterialTheme.typography.bodyLarge
            )
            AnimatedContent(
                targetState = enabled,
                transitionSpec = { expressiveFade(motion) },
                label = "tap-service-state"
            ) { on ->
                Text(
                    if (on) {
                        stringResource(R.string.tap_settings_on)
                    } else {
                        stringResource(R.string.tap_settings_off)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        AnimatedContent(
            targetState = enabled,
            transitionSpec = { expressiveFade(motion) },
            label = "tap-service-action"
        ) { on ->
            if (on) {
                AssistChip(
                    onClick = onOpenSettings,
                    label = { Text(stringResource(R.string.tap_settings_opened)) }
                )
            } else {
                FilledTonalButton(
                    onClick = onOpenSettings,
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.tap_settings_action))
                }
            }
        }
    }
    Text(
        stringResource(R.string.tap_settings_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 62.dp, end = 16.dp, bottom = 12.dp)
    )
}
