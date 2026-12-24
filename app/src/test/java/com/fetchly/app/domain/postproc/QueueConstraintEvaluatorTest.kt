package com.fetchly.app.domain.postproc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueConstraintEvaluatorTest {

    private val idealDevice = QueueDeviceState(
        isWifi = true,
        isMetered = false,
        batteryPercent = 65,
        isCharging = false,
    )

    @Test
    fun allowsWhenNoConstraintsAreActive() {
        val policy = QueueConstraintPolicy(wifiOnly = false, minBatteryPercent = 0)
        val result = QueueConstraintEvaluator.evaluate(
            policy = policy,
            state = QueueDeviceState(isWifi = false, isMetered = true, batteryPercent = 5),
        )
        assertTrue(result is QueueConstraintResult.Allowed)
    }

    @Test
    fun wifiOnlyDefersOnCellularAndMeteredWifi() {
        val policy = QueueConstraintPolicy(wifiOnly = true, minBatteryPercent = 0)

        val cellular = QueueConstraintEvaluator.evaluate(
            policy = policy,
            state = idealDevice.copy(isWifi = false),
        ) as QueueConstraintResult.Deferred
        assertEquals(listOf(ConstraintDeferReason.WIFI_REQUIRED), cellular.reasons)
        assertEquals(ConstraintDeferReason.WIFI_REQUIRED, cellular.primaryReason)
        assertTrue(cellular.summary.contains("Wi-Fi required"))

        val meteredWifi = QueueConstraintEvaluator.evaluate(
            policy = policy,
            state = idealDevice.copy(isWifi = true, isMetered = true),
        ) as QueueConstraintResult.Deferred
        assertEquals(listOf(ConstraintDeferReason.METERED_WIFI_BLOCKED), meteredWifi.reasons)

        val allowedMetered = QueueConstraintEvaluator.evaluate(
            policy = policy.copy(allowMeteredWifi = true),
            state = idealDevice.copy(isWifi = true, isMetered = true),
        )
        assertTrue(allowedMetered is QueueConstraintResult.Allowed)
    }

    @Test
    fun minBatteryDefersBelowThresholdAndRespectsChargingOverride() {
        val policy = QueueConstraintPolicy(
            wifiOnly = false,
            minBatteryPercent = 20,
            allowLowBatteryWhileCharging = true,
        )

        val below = QueueConstraintEvaluator.evaluate(
            policy = policy,
            state = idealDevice.copy(batteryPercent = 19, isCharging = false),
        ) as QueueConstraintResult.Deferred
        assertEquals(listOf(ConstraintDeferReason.LOW_BATTERY), below.reasons)
        assertTrue(below.summary.contains("19% < 20%"))

        val atThreshold = QueueConstraintEvaluator.evaluate(
            policy = policy,
            state = idealDevice.copy(batteryPercent = 20, isCharging = false),
        )
        assertTrue(atThreshold is QueueConstraintResult.Allowed)

        val whileChargingAllowed = QueueConstraintEvaluator.evaluate(
            policy = policy,
            state = idealDevice.copy(batteryPercent = 10, isCharging = true),
        )
        assertTrue(whileChargingAllowed is QueueConstraintResult.Allowed)

        val strictBattery = QueueConstraintEvaluator.evaluate(
            policy = policy.copy(allowLowBatteryWhileCharging = false),
            state = idealDevice.copy(batteryPercent = 10, isCharging = true),
        ) as QueueConstraintResult.Deferred
        assertEquals(listOf(ConstraintDeferReason.LOW_BATTERY), strictBattery.reasons)
    }

    @Test
    fun reportsBothWifiAndBatteryReasonsWhenBothFail() {
        val policy = QueueConstraintPolicy(wifiOnly = true, minBatteryPercent = 30)
        val result = QueueConstraintEvaluator.evaluate(
            policy = policy,
            state = QueueDeviceState(isWifi = false, batteryPercent = 12, isCharging = false),
        ) as QueueConstraintResult.Deferred

        assertEquals(
            listOf(ConstraintDeferReason.WIFI_REQUIRED, ConstraintDeferReason.LOW_BATTERY),
            result.reasons,
        )
        assertEquals(ConstraintDeferReason.WIFI_REQUIRED, result.primaryReason)
        assertTrue(result.summary.contains("Wi-Fi required"))
        assertTrue(result.summary.contains("12% < 30%"))
    }

    @Test
    fun convertsToSchedulePolicyWithClampedBattery() {
        val schedule = QueueConstraintPolicy(wifiOnly = true, minBatteryPercent = 140).toSchedulePolicy()
        assertTrue(schedule.wifiOnly)
        assertEquals(100, schedule.minBatteryPercent)
    }
}
