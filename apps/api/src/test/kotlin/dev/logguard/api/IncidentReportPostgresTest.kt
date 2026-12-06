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
import org.junit.jupiter.api.assertThrows
import org.mockito.Mockito
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import java.util.UUID

class IncidentReportPostgresTest {
    companion object {
        private val siteId = UUID.fromString("00000000-0000-0000-0000-000000000001")
        private val incidentId = UUID.fromString("10000000-0000-0000-0000-000000000001")
        private val signalId = UUID.fromString("20000000-0000-0000-0000-000000000001")

        private val postgres = EmbeddedPostgres.builder().setPort(0).start()

        @AfterAll
        @JvmStatic
        fun stopPostgres() = postgres.close()
    }

    private lateinit var jdbc: JdbcTemplate
    private lateinit var service: IncidentReportService

    @BeforeEach
    fun setUp() {
        val dataSource = postgres.postgresDatabase
        Flyway.configure().dataSource(dataSource).cleanDisabled(false).load().apply {
            clean()
            migrate()
        }
        jdbc = JdbcTemplate(dataSource)
        val objectMapper = ObjectMapper().registerKotlinModule().registerModule(JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
        val analysisService = Mockito.mock(GenerativeAnalysisService::class.java)
        service = IncidentReportService(
            jdbc = jdbc,
            objectMapper = objectMapper,
            analysisService = analysisService,
            snapshotFactory = IncidentReportSnapshotFactory(objectMapper),
            siteId = siteId,
        )
        seedIncident()
    }

    @Test
    fun `report versions remain immutable after incident changes`() {
        val version1 = service.create(incidentId)

        jdbc.update("UPDATE incidents SET status='investigating' WHERE id=?", incidentId)
        jdbc.update(
            "INSERT INTO incident_notes(incident_id,author,content) VALUES (?,?,?)",
            incidentId, "operator", "checked upstream health",
        )
        val version2 = service.create(incidentId)
        val loadedVersion1 = service.get(incidentId, 1)

        assertThat(version1.version).isEqualTo(1)
        assertThat(version2.version).isEqualTo(2)
        assertThat(loadedVersion1.snapshot.path("incident").path("status").asText()).isEqualTo("open")
        assertThat(loadedVersion1.snapshot.path("notes").size()).isZero()
        assertThat(version2.snapshot.path("incident").path("status").asText()).isEqualTo("investigating")
        assertThat(version2.snapshot.path("notes").size()).isEqualTo(1)
    }

    @Test
    fun `database rejects update and delete of generated reports`() {
        service.create(incidentId)

        assertThrows<DataAccessException> {
            jdbc.update("UPDATE incident_reports SET version=2 WHERE incident_id=?", incidentId)
        }
        assertThrows<DataAccessException> {
            jdbc.update("DELETE FROM incident_reports WHERE incident_id=?", incidentId)
        }
        assertThat(service.list(incidentId)).hasSize(1)
    }

    private fun seedIncident() {
        jdbc.update(
            """INSERT INTO incidents(id,site_id,title,type,severity,status,opened_at,last_signal_at)
               VALUES (?,?,?,'latency','warning','open','2026-12-01T10:00:00Z','2026-12-01T10:01:00Z')""",
            incidentId, siteId, "Checkout latency anomaly",
        )
        jdbc.update(
            """INSERT INTO detection_signals
               (id,site_id,detector_key,detector_version,bucket_start,observed,baseline,threshold,severity,reason,evidence)
               VALUES (?,?,'isolation_forest','model-v1','2026-12-01T10:00:00Z',0.91,0.15,0.70,'warning',
                       'anomaly score exceeded threshold','{}'::jsonb)""",
            signalId, siteId,
        )
        jdbc.update("INSERT INTO incident_signals(incident_id,signal_id) VALUES (?,?)", incidentId, signalId)
        jdbc.update(
            """INSERT INTO log_events
               (site_id,event_id,occurred_at,method,path,status,duration_ms,request_id)
               VALUES (?,gen_random_uuid(),'2026-12-01T10:00:30Z','POST','/api/orders',503,1250,'request-1')""",
            siteId,
        )
    }
}
