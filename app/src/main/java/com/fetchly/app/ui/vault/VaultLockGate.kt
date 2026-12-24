package com.fetchly.app.ui.vault

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.fetchly.app.domain.vault.PrivateVaultManager
import com.fetchly.app.domain.vault.VaultLockState
import com.fetchly.app.ui.theme.ApolloActionEdge
import com.fetchly.app.ui.theme.ApolloActionFill
import com.fetchly.app.ui.theme.ApolloActionInk
import com.fetchly.app.ui.theme.TheatreStepShape

/**
 * Apollo Marble Theatre-styled Private Vault lock gate.
 * When [lockState.isLocked] is true, renders a PIN keypad + optional biometric prompt trigger.
 * When unlocked, renders [content].
 */
@Composable
fun VaultLockGate(
    lockState: VaultLockState,
    onSubmitPin: (String) -> Unit,
    modifier: Modifier = Modifier,
    onRequestBiometric: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    if (!lockState.isLocked) {
        content()
        return
    }

    var pinInput by remember { mutableStateOf("") }
    val colors = MaterialTheme.colorScheme

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(16.dp),
        shape = TheatreStepShape,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outline),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .background(colors.surfaceVariant, CutCornerShape(8.dp))
                    .border(1.dp, colors.outline, CutCornerShape(8.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = "Private Vault Locked",
                    tint = colors.primary,
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = "Private Vault",
                style = MaterialTheme.typography.titleLarge,
                color = colors.onSurface,
                fontWeight = FontWeight.SemiBold,
            )

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = if (lockState.failedAttempts > 0) {
                    "Incorrect PIN (${lockState.failedAttempts}). Try again."
                } else {
                    "Enter your vault PIN to view hidden downloads."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (lockState.failedAttempts > 0) colors.error else colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            Spacer(modifier = Modifier.height(20.dp))

            // PIN dot indicator row
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(PrivateVaultManager.MIN_PIN_LENGTH.coerceAtLeast(pinInput.length)) { index ->
                    val filled = index < pinInput.length
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .background(
                                color = if (filled) colors.primary else colors.surfaceVariant,
                                shape = CircleShape,
                            )
                            .border(1.dp, colors.outline, CircleShape),
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            // Numeric keypad
            val rows = listOf(
                listOf("1", "2", "3"),
                listOf("4", "5", "6"),
                listOf("7", "8", "9"),
            )
            rows.forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                ) {
                    row.forEach { digit ->
                        VaultKeypadButton(
                            label = digit,
                            onClick = {
                                if (pinInput.length < PrivateVaultManager.MAX_PIN_LENGTH) {
                                    pinInput += digit
                                }
                            },
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            // Bottom row: Clear, 0, Backspace
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            ) {
                OutlinedButton(
                    onClick = { pinInput = "" },
                    shape = CutCornerShape(6.dp),
                    border = BorderStroke(1.dp, colors.outlineVariant),
                    modifier = Modifier.width(72.dp).height(48.dp),
                ) {
                    Text("CLR", style = MaterialTheme.typography.labelMedium)
                }
                VaultKeypadButton(
                    label = "0",
                    onClick = {
                        if (pinInput.length < PrivateVaultManager.MAX_PIN_LENGTH) {
                            pinInput += "0"
                        }
                    },
                )
                OutlinedButton(
                    onClick = { if (pinInput.isNotEmpty()) pinInput = pinInput.dropLast(1) },
                    shape = CutCornerShape(6.dp),
                    border = BorderStroke(1.dp, colors.outlineVariant),
                    modifier = Modifier.width(72.dp).height(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Clear,
                        contentDescription = "Backspace",
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Button(
                onClick = {
                    val candidate = pinInput
                    pinInput = ""
                    onSubmitPin(candidate)
                },
                enabled = pinInput.length >= PrivateVaultManager.MIN_PIN_LENGTH,
                shape = CutCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ApolloActionFill,
                    contentColor = ApolloActionInk,
                ),
                border = BorderStroke(1.dp, ApolloActionEdge),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Unlock Vault")
            }

            if (lockState.biometricEnabled && onRequestBiometric != null) {
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onRequestBiometric,
                    shape = CutCornerShape(8.dp),
                    border = BorderStroke(1.dp, colors.outline),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Lock,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Use Biometrics")
                }
            }
        }
    }
}

@Composable
private fun VaultKeypadButton(
    label: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    OutlinedButton(
        onClick = onClick,
        shape = CutCornerShape(6.dp),
        border = BorderStroke(1.dp, colors.outlineVariant),
        modifier = Modifier.width(72.dp).height(48.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = colors.onSurface,
        )
    }
}
