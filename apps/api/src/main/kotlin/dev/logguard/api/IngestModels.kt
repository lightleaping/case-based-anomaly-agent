package dev.logguard.api

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.databind.PropertyNamingStrategies
import com.fasterxml.jackson.databind.annotation.JsonNaming
import jakarta.validation.Valid
import jakarta.validation.constraints.*
import java.time.Instant
import java.util.UUID

@JsonIgnoreProperties(ignoreUnknown = false)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
data class LogEventRequest(
    val eventId: UUID,
    val occurredAt: Instant,
    @field:Pattern(regexp = "GET|POST|PUT|PATCH|DELETE|HEAD|OPTIONS") val method: String,
    @field:Pattern(regexp = "/[^?]*") @field:Size(max = 2048) val path: String,
    @field:Min(100) @field:Max(599) val status: Int,
    @field:DecimalMin("0") @field:DecimalMax("3600000") val durationMs: Double,
    @field:PositiveOrZero val bytesSent: Long? = null,
    @field:Pattern(regexp = "[0-9a-f]{64}") val clientIpHash: String? = null,
    @field:Size(max = 512) val userAgent: String? = null,
    @field:Size(max = 128) val requestId: String? = null,
    @field:Size(max = 128) val upstream: String? = null,
)

@JsonIgnoreProperties(ignoreUnknown = false)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
data class IngestBatchRequest(
    val batchId: UUID,
    @field:NotBlank @field:Size(max = 128) val collectorId: String,
    @field:NotBlank @field:Size(max = 32) val collectorVersion: String,
    @field:Size(min = 1, max = 500) val events: List<@Valid LogEventRequest>,
)

data class IngestBatchResponse(val batchId: UUID, val accepted: Int, val duplicates: Int, val rejected: Int = 0)
data class OverviewPoint(val bucketStart: Instant, val requests: Long, val errors5xx: Long, val p95DurationMs: Double)

data class MetricFeatures(
    val bucketStart: Instant,
    val requestCount: Long,
    val error4xxCount: Long,
    val error5xxCount: Long,
    val durationMeanMs: Double,
    val durationP50Ms: Double,
    val durationP95Ms: Double,
    val durationP99Ms: Double,
    val uniquePathCount: Long,
    val collectorLagSeconds: Double,
    val missingRate: Double,
) {
    val rate2xx: Double get() = ((requestCount - error4xxCount - error5xxCount).coerceAtLeast(0)).toDouble() / requestCount.coerceAtLeast(1)
    val rate4xx: Double get() = error4xxCount.toDouble() / requestCount.coerceAtLeast(1)
    val rate5xx: Double get() = error5xxCount.toDouble() / requestCount.coerceAtLeast(1)
}

