package dev.logguard.api

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant

class DetectionTest {
    private fun bucket(
        requests: Long = 100, errors5xx: Long = 0, p95: Double = 100.0,
        lag: Double = 0.0, missing: Double = 0.0,
    ) = MetricFeatures(
        Instant.parse("2026-01-01T00:00:00Z"), requests, 0, errors5xx, 50.0, 40.0,
        p95, p95, 4, lag, missing,
    )

    @Test fun `rules report errors latency and collection quality independently`() {
        val findings = RuleDetector.evaluate(bucket(errors5xx = 20, p95 = 2500.0, lag = 31.0, missing = .25))
        assertEquals(
            setOf("rule.5xx_rate", "rule.p95_latency", "rule.collector_lag", "rule.missing_rate"),
            findings.map { it.key }.toSet(),
        )
    }

    @Test fun `error rule requires minimum sample size`() {
        assertTrue(RuleDetector.evaluate(bucket(requests = 10, errors5xx = 10)).none { it.key == "rule.5xx_rate" })
    }

    @Test fun `circuit opens after failures and permits half open request after duration`() {
        var now = Instant.parse("2026-01-01T00:00:00Z")
        val circuit = AiCircuitBreaker(2, Duration.ofSeconds(30)) { now }
        assertTrue(circuit.allowsRequest())
        circuit.recordFailure(); assertTrue(circuit.allowsRequest())
        circuit.recordFailure(); assertFalse(circuit.allowsRequest())
        now = now.plusSeconds(31)
        assertTrue(circuit.allowsRequest())
        circuit.recordSuccess(); assertTrue(circuit.allowsRequest())
    }

    @Test fun `incident workflow accepts only explicit transitions`() {
        IncidentWorkflow.requireTransition("open", "investigating")
        IncidentWorkflow.requireTransition("investigating", "resolved")
        IncidentWorkflow.requireTransition("resolved", "closed")
        assertThrows(IllegalArgumentException::class.java) { IncidentWorkflow.requireTransition("open", "resolved") }
        assertThrows(IllegalArgumentException::class.java) { IncidentWorkflow.requireTransition("closed", "open") }
    }
}

