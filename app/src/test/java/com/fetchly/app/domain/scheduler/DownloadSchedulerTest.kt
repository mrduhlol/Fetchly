package com.fetchly.app.domain.scheduler

import com.fetchly.app.domain.scheduler.ScheduleDecision.ALLOW
import com.fetchly.app.domain.scheduler.ScheduleDecision.DEFER
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadSchedulerTest {
    private val device = DeviceConditions(
        isWifi = true, isMetered = false, batteryPercent = 50, isCharging = false, currentHour24 = 0,
    )
    private val overnight = SchedulePolicy(quietHoursStart = 23, quietHoursEnd = 6)

    private fun decision(
        policy: SchedulePolicy,
        conditions: DeviceConditions = device,
        size: Int = 100,
        priority: TaskPriority = TaskPriority.NORMAL,
    ) = DownloadScheduler.evaluate(policy, conditions, size, priority)

    @Test fun wifiOnlyRequiresUnmeteredWifi() {
        val policy = SchedulePolicy(wifiOnly = true)
        val blocked = DEFER(DeferReason.WIFI_REQUIRED)
        assertEquals(blocked, decision(policy, device.copy(isWifi = false)))
        assertEquals(blocked, decision(policy, device.copy(isMetered = true)))
        assertEquals(ALLOW, decision(policy))
        assertEquals(ALLOW, decision(SchedulePolicy(), device.copy(isWifi = false, isMetered = true)))
    }

    @Test fun batteryMinimumIsInclusiveEvenWhileCharging() {
        val policy = SchedulePolicy(minBatteryPercent = 50)
        assertEquals(ALLOW, decision(policy))
        val low = device.copy(batteryPercent = 49)
        assertEquals(DEFER(DeferReason.LOW_BATTERY), decision(policy, low))
        assertEquals(DEFER(DeferReason.LOW_BATTERY), decision(policy, low.copy(isCharging = true)))
    }

    @Test fun chargingRequiredFromSizeThresholdOnward() {
        val policy = SchedulePolicy(requireChargingForLargeMb = 100)
        assertEquals(ALLOW, decision(policy, size = 99))
        assertEquals(DEFER(DeferReason.CHARGING_REQUIRED), decision(policy))
        assertEquals(ALLOW, decision(policy, device.copy(isCharging = true), size = 101))
    }

    @Test fun overnightWindowIncludesStartAndExcludesEnd() {
        for (hour in 0..23) {
            val expected = if (hour == 23 || hour < 6) DEFER(DeferReason.QUIET_HOURS) else ALLOW
            assertEquals("hour $hour", expected, decision(overnight, device.copy(currentHour24 = hour)))
        }
    }

    @Test fun daytimeWindowAlsoAppliesToBackgroundTasks() {
        val policy = SchedulePolicy(quietHoursStart = 8, quietHoursEnd = 12)
        for (hour in 0..23) {
            val expected = if (hour in 8..11) DEFER(DeferReason.QUIET_HOURS) else ALLOW
            assertEquals("hour $hour", expected,
                decision(policy, device.copy(currentHour24 = hour), priority = TaskPriority.BACKGROUND))
        }
    }

    @Test fun incompleteOrEmptyWindowsAreDisabled() {
        assertEquals(ALLOW, decision(overnight.copy(quietHoursStart = null)))
        assertEquals(ALLOW, decision(overnight.copy(quietHoursEnd = null)))
        assertEquals(ALLOW, decision(overnight.copy(quietHoursStart = 6)))
    }

    @Test fun urgentOverridesOnlyQuietHours() {
        val urgent = TaskPriority.URGENT
        assertEquals(ALLOW, decision(overnight, priority = urgent))
        assertEquals(DEFER(DeferReason.WIFI_REQUIRED),
            decision(overnight.copy(wifiOnly = true), device.copy(isWifi = false), priority = urgent))
        assertEquals(DEFER(DeferReason.LOW_BATTERY),
            decision(overnight.copy(minBatteryPercent = 51), priority = urgent))
        assertEquals(DEFER(DeferReason.CHARGING_REQUIRED),
            decision(overnight.copy(requireChargingForLargeMb = 50), priority = urgent))
    }

    @Test fun bandwidthSplitNeverExceedsBudget() {
        val policy = SchedulePolicy(maxBandwidthKbps = 1000)
        fun cap(count: Int) = DownloadScheduler.computePerTaskBandwidthCapKbps(policy, count)
        assertEquals(1000, cap(1))
        assertEquals(250, cap(4))
        assertEquals(333, cap(3))
        assertEquals(0, cap(1001))
        assertNull(cap(0))
        assertNull(cap(-1))
        assertNull(DownloadScheduler.computePerTaskBandwidthCapKbps(SchedulePolicy(), 2))
    }
}
