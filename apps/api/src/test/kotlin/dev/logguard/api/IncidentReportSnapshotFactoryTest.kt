package dev.logguard.api

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class IncidentReportSnapshotFactoryTest {
    private val objectMapper = ObjectMapper().registerKotlinModule().registerModule(JavaTimeModule())
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
    private val factory = IncidentReportSnapshotFactory(objectMapper)

    @Test
    fun `snapshot does not change when mutable source data changes`() {
        val incident = mutableMapOf<String, Any?>("id" to "incident-1", "status" to "open")
        val notes = mutableListOf<Map<String, Any?>>(mapOf("content" to "first investigation note"))
        val generatedAt = Instant.parse("2026-12-01T10:00:00Z")

        val snapshot = factory.create(
            version = 1,
            generatedAt = generatedAt,
            incident = incident,
            signals = emptyList(),
            representativeLogs = emptyList(),
            notes = notes,
            statusHistory = emptyList(),
            generativeAnalysis = null,
        )

        incident["status"] = "closed"
        notes += mapOf("content" to "later note")

        assertThat(snapshot.path("version").asInt()).isEqualTo(1)
        assertThat(snapshot.path("generated_at").asText()).isEqualTo(generatedAt.toString())
        assertThat(snapshot.path("incident").path("status").asText()).isEqualTo("open")
        assertThat(snapshot.path("notes").size()).isEqualTo(1)
        assertThat(snapshot.path("notes").path(0).path("content").asText()).isEqualTo("first investigation note")
    }

    @Test
    fun `snapshot always records the report schema version`() {
        val snapshot = factory.create(
            version = 2,
            generatedAt = Instant.parse("2026-12-01T10:05:00Z"),
            incident = mapOf("id" to "incident-1"),
            signals = emptyList(),
            representativeLogs = emptyList(),
            notes = emptyList(),
            statusHistory = emptyList(),
            generativeAnalysis = null,
        )

        assertThat(snapshot.path("schema_version").asText()).isEqualTo("incident-report/v1")
        assertThat(snapshot.path("version").asInt()).isEqualTo(2)
    }
}
