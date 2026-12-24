package com.fetchly.app.ui.postproc

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fetchly.app.domain.postproc.QueueConstraintEvaluator
import com.fetchly.app.domain.postproc.QueueConstraintPolicy
import com.fetchly.app.domain.postproc.QueueConstraintResult
import com.fetchly.app.domain.postproc.QueueDeviceState
import com.fetchly.app.ui.theme.ApolloActionEdge
import com.fetchly.app.ui.theme.ApolloActionFill
import com.fetchly.app.ui.theme.ApolloActionInk
import com.fetchly.app.ui.theme.TheatreStepShape
import kotlin.math.roundToInt

/**
 * Apollo Marble Theatre-styled card for configuring Wi-Fi-only and minimum battery
 * download queue constraints, with an optional live evaluation status badge.
 */
@Composable
fun QueueConstraintsCard(
    policy: QueueConstraintPolicy,
    onPolicyChange: (QueueConstraintPolicy) -> Unit,
    modifier: Modifier = Modifier,
    deviceState: QueueDeviceState? = null,
) {
    val colors = MaterialTheme.colorScheme
    val evaluation = deviceState?.let { QueueConstraintEvaluator.evaluate(policy, it) }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = TheatreStepShape,
        color = colors.surface,
        contentColor = colors.onSurface,
        border = BorderStroke(1.dp, ApolloActionEdge.copy(alpha = 0.65f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Queue Constraints",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                    )
                    Text(
                        text = "Pause queued downloads until network and power match",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }

                if (evaluation != null) {
                    ConstraintStatusBadge(result = evaluation)
                }
            }

            if (evaluation is QueueConstraintResult.Deferred) {
                Text(
                    text = evaluation.summary,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.tertiary,
                    fontWeight = FontWeight.Medium,
                )
            }

            ConstraintToggleRow(
                title = "Wi-Fi only",
                subtitle = "Defer downloads on cellular or metered networks",
                checked = policy.wifiOnly,
                onCheckedChange = { onPolicyChange(policy.copy(wifiOnly = it)) },
            )

            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Minimum battery",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = colors.onSurface,
                    )
                    Text(
                        text = if (policy.clampedMinBatteryPercent == 0) {
                            "Off"
                        } else {
                            "${policy.clampedMinBatteryPercent}%"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.tertiary,
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                Slider(
                    value = policy.clampedMinBatteryPercent.toFloat(),
                    onValueChange = { raw ->
                        val snapped = ((raw / 5f).roundToInt() * 5).coerceIn(0, 80)
                        onPolicyChange(policy.copy(minBatteryPercent = snapped))
                    },
                    valueRange = 0f..80f,
                    steps = 15,
                    colors = SliderDefaults.colors(
                        thumbColor = ApolloActionFill,
                        activeTrackColor = ApolloActionEdge,
                        inactiveTrackColor = colors.surfaceVariant,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (policy.clampedMinBatteryPercent > 0) {
                ConstraintToggleRow(
                    title = "Allow while charging",
                    subtitle = "Start queued items even below the battery floor when plugged in",
                    checked = policy.allowLowBatteryWhileCharging,
                    onCheckedChange = {
                        onPolicyChange(policy.copy(allowLowBatteryWhileCharging = it))
                    },
                )
            }
        }
    }
}

@Composable
private fun ConstraintToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = colors.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = ApolloActionInk,
                checkedTrackColor = ApolloActionFill,
                checkedBorderColor = ApolloActionEdge,
            ),
        )
    }
}

@Composable
private fun ConstraintStatusBadge(result: QueueConstraintResult) {
    val colors = MaterialTheme.colorScheme
    val isAllowed = result is QueueConstraintResult.Allowed
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (isAllowed) colors.primaryContainer else colors.surfaceVariant,
        contentColor = if (isAllowed) colors.onPrimaryContainer else colors.tertiary,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Text(
            text = if (isAllowed) "Ready" else "Deferred",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}
