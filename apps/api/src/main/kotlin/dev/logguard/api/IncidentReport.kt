package dev.logguard.api

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.*
import java.time.Instant
import java.sql.Timestamp
import java.util.UUID

data class ReportView(
    val id: UUID, val incidentId: UUID, val version: Int, val snapshot: JsonNode, val generatedAt: Instant,
)
data class ReportSummary(val id: UUID, val version: Int, val generatedAt: Instant)

@Component
class IncidentReportSnapshotFactory(private val objectMapper: ObjectMapper) {
    fun create(
        version: Int,
        generatedAt: Instant,
        incident: Map<String, Any?>,
        signals: List<Map<String, Any?>>,
        representativeLogs: List<Map<String, Any?>>,
        notes: List<Map<String, Any?>>,
        statusHistory: List<Map<String, Any?>>,
        generativeAnalysis: AnalysisView?,
    ): JsonNode = objectMapper.valueToTree(mapOf(
        "schema_version" to "incident-report/v1",
        "version" to version,
        "generated_at" to generatedAt,
        "incident" to incident,
        "signals" to signals,
        "representative_logs" to representativeLogs,
        "notes" to notes,
        "status_history" to statusHistory,
        "generative_analysis" to generativeAnalysis,
    ))
}

@Service
class IncidentReportService(
    private val jdbc: JdbcTemplate,
    private val objectMapper: ObjectMapper,
    private val analysisService: GenerativeAnalysisService,
    private val snapshotFactory: IncidentReportSnapshotFactory,
    @Value("\${logguard.site-id}") private val siteId: UUID,
) {
    @Transactional
    fun create(incidentId: UUID): ReportView {
        val incident = jdbc.query(
            """SELECT id,title,type,severity,status,opened_at,last_signal_at,closed_at,false_positive,
                      source_kind,source_reference,source_license,injected_fault
               FROM incidents WHERE id=? AND site_id=? FOR UPDATE""",
            { rs, _ -> mapOf(
                "id" to rs.getObject(1,UUID::class.java),"title" to rs.getString(2),"type" to rs.getString(3),
                "severity" to rs.getString(4),"status" to rs.getString(5),"opened_at" to rs.getTimestamp(6).toInstant(),
                "last_signal_at" to rs.getTimestamp(7).toInstant(),"closed_at" to rs.getTimestamp(8)?.toInstant(),
                "false_positive" to rs.getBoolean(9),"source_kind" to rs.getString(10),
                "source_reference" to rs.getString(11),"source_license" to rs.getString(12),
                "injected_fault" to rs.getBoolean(13)) }, incidentId, siteId
        ).firstOrNull() ?: throw IncidentNotFound()
        val signals = jdbc.query(
            """SELECT d.id,d.detector_key,d.detector_version,d.bucket_start,d.observed,d.baseline,d.threshold,d.severity,d.reason
               FROM detection_signals d JOIN incident_signals s ON s.signal_id=d.id WHERE s.incident_id=? ORDER BY d.bucket_start""",
            { rs, _ -> mapOf("id" to rs.getObject(1,UUID::class.java),"detector_key" to rs.getString(2),
                "detector_version" to rs.getString(3),"bucket_start" to rs.getTimestamp(4).toInstant(),"observed" to rs.getDouble(5),
                "baseline" to rs.getObject(6)?.let { rs.getDouble(6) },"threshold" to rs.getDouble(7),
                "severity" to rs.getString(8),"reason" to rs.getString(9)) }, incidentId
        )
        val notes = jdbc.query(
            "SELECT id,author,content,created_at FROM incident_notes WHERE incident_id=? ORDER BY created_at",
            { rs, _ -> mapOf("id" to rs.getObject(1,UUID::class.java),"author" to rs.getString(2),
                "content" to rs.getString(3),"created_at" to rs.getTimestamp(4).toInstant()) }, incidentId
        )
        val history = jdbc.query(
            "SELECT from_status,to_status,changed_by,changed_at FROM incident_status_history WHERE incident_id=? ORDER BY changed_at,id",
            { rs, _ -> mapOf("from_status" to rs.getString(1),"to_status" to rs.getString(2),
                "changed_by" to rs.getString(3),"changed_at" to rs.getTimestamp(4).toInstant()) }, incidentId
        )
        val logs = jdbc.query(
            """SELECT event_id,occurred_at,method,path,status,duration_ms,request_id FROM log_events
               WHERE site_id=? AND occurred_at BETWEEN CAST(? AS timestamptz) - interval '5 minutes'
                   AND CAST(? AS timestamptz) + interval '5 minutes'
               ORDER BY (CASE WHEN status>=500 THEN 0 ELSE 1 END),duration_ms DESC LIMIT 30""",
            { rs, _ -> mapOf("event_id" to rs.getObject(1,UUID::class.java),"occurred_at" to rs.getTimestamp(2).toInstant(),
                "method" to rs.getString(3),"path" to rs.getString(4),"status" to rs.getInt(5),
                "duration_ms" to rs.getDouble(6),"request_id" to rs.getString(7)) },
            siteId, Timestamp.from(incident["opened_at"] as Instant), Timestamp.from(incident["last_signal_at"] as Instant)
        )
        val version = (jdbc.queryForObject("SELECT COALESCE(max(version),0)+1 FROM incident_reports WHERE incident_id=?", Int::class.java, incidentId) ?: 1)
        val generatedAt = Instant.now()
        val snapshot = snapshotFactory.create(
            version = version,
            generatedAt = generatedAt,
            incident = incident,
            signals = signals,
            representativeLogs = logs,
            notes = notes,
            statusHistory = history,
            generativeAnalysis = analysisService.latest(incidentId),
        )
        val json = objectMapper.writeValueAsString(snapshot)
        return jdbc.queryForObject(
            """INSERT INTO incident_reports(incident_id,version,snapshot,generated_at) VALUES (?,?,CAST(? AS jsonb),?)
               RETURNING id,incident_id,version,snapshot,generated_at""",
            { rs, _ -> toView(rs) }, incidentId, version, json, Timestamp.from(generatedAt)
        )!!
    }

    fun list(incidentId: UUID): List<ReportSummary> = jdbc.query(
        """SELECT r.id,r.version,r.generated_at FROM incident_reports r JOIN incidents i ON i.id=r.incident_id
           WHERE r.incident_id=? AND i.site_id=? ORDER BY r.version DESC""",
        { rs, _ -> ReportSummary(rs.getObject(1,UUID::class.java),rs.getInt(2),rs.getTimestamp(3).toInstant()) }, incidentId, siteId
    )

    fun get(incidentId: UUID, version: Int): ReportView = jdbc.query(
        """SELECT r.id,r.incident_id,r.version,r.snapshot,r.generated_at FROM incident_reports r
           JOIN incidents i ON i.id=r.incident_id WHERE r.incident_id=? AND r.version=? AND i.site_id=?""",
        { rs, _ -> toView(rs) }, incidentId, version, siteId
    ).firstOrNull() ?: throw ReportNotFound()

    private fun toView(rs: java.sql.ResultSet) = ReportView(
        rs.getObject(1,UUID::class.java),rs.getObject(2,UUID::class.java),rs.getInt(3),
        objectMapper.readTree(rs.getString(4)),rs.getTimestamp(5).toInstant(),
    )
}

@RestController
@RequestMapping("/api/v1/incidents/{incidentId}/reports")
class IncidentReportController(private val service: IncidentReportService) {
    @PostMapping fun create(@PathVariable incidentId: UUID) = service.create(incidentId)
    @GetMapping fun list(@PathVariable incidentId: UUID) = service.list(incidentId)
    @GetMapping("/{version}") fun get(@PathVariable incidentId: UUID, @PathVariable version: Int) = service.get(incidentId,version)
}

@org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.NOT_FOUND)
class ReportNotFound : RuntimeException("report_not_found")

