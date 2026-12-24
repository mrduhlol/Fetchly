package com.fetchly.app.domain.postproc

import com.fetchly.app.domain.scheduler.SchedulePolicy

/**
 * User-configurable queue constraints controlling when queued downloads may start.
 */
data class QueueConstraintPolicy(
    val wifiOnly: Boolean = false,
    val minBatteryPercent: Int = 15,
    val allowLowBatteryWhileCharging: Boolean = true,
    val allowMeteredWifi: Boolean = false,
) {
    val clampedMinBatteryPercent: Int
        get() = minBatteryPercent.coerceIn(0, 100)

    fun toSchedulePolicy(): SchedulePolicy = SchedulePolicy(
        wifiOnly = wifiOnly,
        minBatteryPercent = clampedMinBatteryPercent,
    )
}

/**
 * Snapshot of current device network and power state for queue constraint evaluation.
 */
data class QueueDeviceState(
    val isWifi: Boolean,
    val isMetered: Boolean = false,
    val batteryPercent: Int,
    val isCharging: Boolean = false,
)

/**
 * Specific reason a queued download is deferred by [QueueConstraintEvaluator].
 */
enum class ConstraintDeferReason(val label: String) {
    WIFI_REQUIRED("Waiting for Wi-Fi"),
    METERED_WIFI_BLOCKED("Waiting for unmetered Wi-Fi"),
    LOW_BATTERY("Battery below minimum"),
}

/**
 * Result of evaluating [QueueConstraintPolicy] against [QueueDeviceState].
 */
sealed interface QueueConstraintResult {
    val summary: String

    data class Allowed(
        override val summary: String = "Ready to download",
    ) : QueueConstraintResult

    data class Deferred(
        val reasons: List<ConstraintDeferReason>,
        override val summary: String,
    ) : QueueConstraintResult {
        init {
            require(reasons.isNotEmpty()) { "Deferred result must contain at least one reason" }
        }

        val primaryReason: ConstraintDeferReason
            get() = reasons.first()
    }
}

/**
 * Evaluates Wi-Fi-only and minimum battery constraints for the download queue.
 */
object QueueConstraintEvaluator {
    fun evaluate(
        policy: QueueConstraintPolicy,
        state: QueueDeviceState,
    ): QueueConstraintResult {
        val reasons = mutableListOf<ConstraintDeferReason>()
        val details = mutableListOf<String>()

        if (policy.wifiOnly) {
            if (!state.isWifi) {
                reasons += ConstraintDeferReason.WIFI_REQUIRED
                details += "Wi-Fi required"
            } else if (state.isMetered && !policy.allowMeteredWifi) {
                reasons += ConstraintDeferReason.METERED_WIFI_BLOCKED
                details += "unmetered Wi-Fi required"
            }
        }

        val minBattery = policy.clampedMinBatteryPercent
        val battery = state.batteryPercent.coerceIn(0, 100)
        val batteryBlocked = minBattery > 0 &&
            battery < minBattery &&
            !(policy.allowLowBatteryWhileCharging && state.isCharging)

        if (batteryBlocked) {
            reasons += ConstraintDeferReason.LOW_BATTERY
            details += "battery $battery% < $minBattery%"
        }

        if (reasons.isEmpty()) {
            val summary = when {
                policy.wifiOnly && minBattery > 0 ->
                    "Allowed on Wi-Fi (${battery}% battery)"
                policy.wifiOnly ->
                    "Allowed on Wi-Fi"
                minBattery > 0 ->
                    "Allowed (${battery}% battery)"
                else ->
                    "Ready to download"
            }
            return QueueConstraintResult.Allowed(summary = summary)
        }

        return QueueConstraintResult.Deferred(
            reasons = reasons,
            summary = "Deferred: ${details.joinToString("; ")}",
        )
    }
}
