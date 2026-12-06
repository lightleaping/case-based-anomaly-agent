package dev.logguard.loadgen

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class RequestPlannerTest {
    @Test
    fun `same seed and configuration produce the same request plan`() {
        val config = RunConfig(scenario = Scenario.S1, seed = 42, durationSeconds = 10, baseRps = 4.0)
        val first = RequestPlanner.plan(config)
        val second = RequestPlanner.plan(config)
        assertEquals(first, second)
        assertEquals(RequestPlanner.sha256(first), RequestPlanner.sha256(second))
    }

    @Test
    fun `different seeds change request sequence`() {
        val first = RequestPlanner.plan(RunConfig(seed = 1, durationSeconds = 10))
        val second = RequestPlanner.plan(RunConfig(seed = 2, durationSeconds = 10))
        assertNotEquals(first.map { it.path }, second.map { it.path })
        assertNotEquals(RequestPlanner.sha256(first), RequestPlanner.sha256(second))
    }

    @Test
    fun `scenario rates and fault profiles match the contract`() {
        val normal = RequestPlanner.plan(RunConfig(scenario = Scenario.S0, durationSeconds = 10, baseRps = 10.0))
        val surge = RequestPlanner.plan(RunConfig(scenario = Scenario.S4, durationSeconds = 10, baseRps = 10.0))
        val drop = RequestPlanner.plan(RunConfig(scenario = Scenario.S5, durationSeconds = 10, baseRps = 10.0))

        assertEquals(100, normal.size)
        assertEquals(500, surge.size)
        assertEquals(10, drop.size)
        assertEquals(60, Scenario.S1.faults.orderFailurePercent)
        assertEquals(800, Scenario.S2.faults.globalDelayMs)
        assertEquals(1_200, Scenario.S3.faults.inventoryDelayMs)
        assertTrue(RequestPlanner.plan(RunConfig(scenario = Scenario.S1, seed = 7, durationSeconds = 10))
            .count { it.path == "/api/orders" } > normal.count { it.path == "/api/orders" })
    }
}
