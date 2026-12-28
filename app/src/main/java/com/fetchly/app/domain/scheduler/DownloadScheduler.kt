package com.fetchly.app.domain.scheduler

data class SchedulePolicy(
    val wifiOnly: Boolean = false,
    val minBatteryPercent: Int = 0,
    val requireChargingForLargeMb: Int? = null,
    val quietHoursStart: Int? = null,
    val quietHoursEnd: Int? = null,
    val maxBandwidthKbps: Int? = null,
)

data class DeviceConditions(
    val isWifi: Boolean,
    val isMetered: Boolean,
    val batteryPercent: Int,
    val isCharging: Boolean,
    val currentHour24: Int,
)

enum class TaskPriority { URGENT, NORMAL, BACKGROUND }
enum class DeferReason { WIFI_REQUIRED, LOW_BATTERY, CHARGING_REQUIRED, QUIET_HOURS }

sealed interface ScheduleDecision {
    object ALLOW : ScheduleDecision
    data class DEFER(val reason: DeferReason) : ScheduleDecision
}

object DownloadScheduler {
    /** Wi-Fi only requires an unmetered Wi-Fi connection. Urgency bypasses quiet hours alone. */
    fun evaluate(
        policy: SchedulePolicy,
        conditions: DeviceConditions,
        estimatedSizeMb: Int,
        priority: TaskPriority,
    ): ScheduleDecision {
        val minBattery = policy.minBatteryPercent.coerceIn(0, 100)
        val currentBattery = conditions.batteryPercent.coerceIn(0, 100)
        val threshold = policy.requireChargingForLargeMb?.takeIf { it > 0 }
        val sizeMb = estimatedSizeMb.coerceAtLeast(0)
        val reason = when {
            policy.wifiOnly && (!conditions.isWifi || conditions.isMetered) -> DeferReason.WIFI_REQUIRED
            currentBattery < minBattery -> DeferReason.LOW_BATTERY
            !conditions.isCharging && threshold != null && sizeMb >= threshold ->
                DeferReason.CHARGING_REQUIRED
            priority != TaskPriority.URGENT && policy.isQuietHour(conditions.currentHour24) ->
                DeferReason.QUIET_HOURS
            else -> return ScheduleDecision.ALLOW
        }
        return ScheduleDecision.DEFER(reason)
    }

    private fun SchedulePolicy.isQuietHour(hour: Int): Boolean {
        val start = quietHoursStart ?: return false
        val end = quietHoursEnd ?: return false
        if (start !in 0..23 || end !in 0..23 || hour !in 0..23 || start == end) return false
        return if (start > end) hour >= start || hour < end else hour in start until end
    }

    /** Null means unlimited or idle. Round down to keep the aggregate within the budget. */
    fun computePerTaskBandwidthCapKbps(policy: SchedulePolicy, activeTaskCount: Int): Int? {
        if (activeTaskCount <= 0) return null
        val budget = policy.maxBandwidthKbps?.takeIf { it >= 0 } ?: return null
        return budget / activeTaskCount
    }
}
