package dev.logguard.api

import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.jdbc.core.JdbcTemplate
import java.util.UUID

class AggregationServiceTest {
    @Test fun `only supported resolutions are accepted`() {
        val service = AggregationService(
            mock(JdbcTemplate::class.java),
            mock(RealtimeMetrics::class.java),
            mock(DetectionOrchestrator::class.java),
            UUID.fromString("00000000-0000-0000-0000-000000000001"),
        )

        assertThrows(IllegalArgumentException::class.java) { service.aggregateResolution(30) }
    }
}

