package com.hubowey.tibetandict.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hubowey.tibetandict.R
import com.hubowey.tibetandict.ui.theme.expressiveFade
import com.hubowey.tibetandict.ui.theme.expressiveMorphShape

/**
 * Compact settings entry for the single user action this feature requires:
 * switching the accessibility service on. The rest (bubble, hotzones,
 * result card) lives entirely inside the bound service.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TapServiceCard(enabled: Boolean, onOpenSettings: () -> Unit) {
    val motion = MaterialTheme.motionScheme
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = expressiveMorphShape(enabled, "tap-card-shape"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer
        )
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.tap_settings_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                    Spacer(Modifier.height(4.dp))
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
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                }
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
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.tap_settings_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer
            )
        }
    }
}
