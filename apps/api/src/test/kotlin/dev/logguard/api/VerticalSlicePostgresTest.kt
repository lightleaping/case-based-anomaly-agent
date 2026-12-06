package dev.logguard.api

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.mockito.stubbing.Answer
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

class VerticalSlicePostgresTest {
    companion object {
        private val siteId = UUID.fromString("00000000-0000-0000-0000-000000000001")
        private val postgres = EmbeddedPostgres.builder().setPort(0).start()

        @AfterAll
        @JvmStatic
        fun stopPostgres() = postgres.close()
    }

    private lateinit var jdbc: JdbcTemplate
    private lateinit var ingest: IngestService
    private lateinit var aggregation: AggregationService
    private lateinit var reports: IncidentReportService

    @BeforeEach
    fun setUp() {
        val dataSource = postgres.postgresDatabase
        Flyway.configure().dataSource(dataSource).cleanDisabled(false).load().apply { clean(); migrate() }
        jdbc = JdbcTemplate(dataSource)
        val mapper = ObjectMapper().registerKotlinModule().registerModule(JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
        val transactions = TransactionTemplate(DataSourceTransactionManager(dataSource))
        val client = Mockito.mock(AiInferenceClient::class.java, Answer { invocation ->
            if (invocation.method.name != "infer") return@Answer Mockito.RETURNS_DEFAULTS.answer(invocation)
            val request = invocation.getArgument<AiInferenceRequest>(0)
            AiInferenceResponse(
                schemaVersion = "metric-inference/v1",
                siteId = request.siteId,
                bucketStart = request.bucketStart,
                results = listOf(
                    AiModelResult("isolation_forest", "iforest-test", .92, .70, true, 4.2, "a".repeat(64)),
                    AiModelResult("autoencoder", "ae-test", .81, .65, true, 7.1, "b".repeat(64)),
                ),
            )
        })
        val store = DetectionStore(jdbc, transactions, mapper)
        val detection = DetectionOrchestrator(client, store, siteId, 3, 30)
        ingest = IngestService(jdbc, siteId, "integration-key", "integration-salt")
        aggregation = AggregationService(jdbc, RealtimeMetrics(), detection, siteId)
        val analysis = Mockito.mock(GenerativeAnalysisService::class.java)
        reports = IncidentReportService(jdbc, mapper, analysis, IncidentReportSnapshotFactory(mapper), siteId)
    }

    @Test
    fun `ingest aggregate detect incident and report remain traceable`() {
        val minute = Instant.now().minus(2, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MINUTES)
        val batch = IngestBatchRequest(
            batchId = UUID.fromString("40000000-0000-0000-0000-000000000001"),
            collectorId = "vertical-slice-collector",
            collectorVersion = "test-v1",
            events = (0 until 30).map { index ->
                LogEventRequest(
                    eventId = UUID.nameUUIDFromBytes("vertical-event-$index".toByteArray()),
                    occurredAt = minute.plusSeconds(index.toLong()),
                    method = if (index < 8) "POST" else "GET",
                    path = if (index < 8) "/api/orders" else "/api/products",
                    status = if (index < 8) 503 else 200,
                    durationMs = if (index < 8) 2_400.0 + index else 120.0 + index,
                    requestId = "vertical-request-$index",
                    upstream = "shop",
                )
            },
        )

        val first = ingest.ingest(batch)
        val replay = ingest.ingest(batch)
        aggregation.aggregate()

        assertThat(first.accepted).isEqualTo(30)
        assertThat(first.duplicates).isZero()
        assertThat(replay).isEqualTo(first)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM log_events", Int::class.java)!!).isEqualTo(30)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM metric_buckets WHERE bucket_seconds=60", Int::class.java)!!).isEqualTo(1)
        // Two threshold rules (5xx, p95), the historical-bucket collector-lag rule,
        // and both deterministic AI models remain independently traceable as signals.
        // The two model signals intentionally correlate into one AI incident.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM detection_signals", Int::class.java)!!).isEqualTo(5)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM incidents", Int::class.java)!!).isEqualTo(4)

        val incidentId = jdbc.queryForObject(
            "SELECT id FROM incidents WHERE type='rule.5xx_rate'", UUID::class.java,
        )!!
        val report = reports.create(incidentId)
        assertThat(report.version).isEqualTo(1)
        assertThat(report.snapshot.path("signals").size()).isEqualTo(1)
        assertThat(report.snapshot.path("representative_logs").size()).isEqualTo(30)
        assertThat(report.snapshot.path("incident").path("id").asText()).isEqualTo(incidentId.toString())
    }
}
