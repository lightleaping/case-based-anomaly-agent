package dev.logguard.api

import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

data class IncidentSummary(
    val id: UUID, val title: String, val type: String, val severity: String, val status: String,
    val openedAt: Instant, val lastSignalAt: Instant, val signalCount: Long, val falsePositive: Boolean,
)
data class SignalView(
    val id: UUID, val detectorKey: String, val detectorVersion: String, val bucketStart: Instant,
    val observed: Double, val baseline: Double?, val threshold: Double, val severity: String, val reason: String,
)
data class IncidentNoteView(val id: UUID, val author: String, val content: String, val createdAt: Instant)
data class StatusHistoryView(val fromStatus: String?, val toStatus: String, val changedBy: String, val changedAt: Instant)
data class IncidentDetail(
    val incident: IncidentSummary, val signals: List<SignalView>, val notes: List<IncidentNoteView>,
    val statusHistory: List<StatusHistoryView>,
)
data class StatusUpdateRequest(val status: String, val changedBy: String = "operator", val falsePositive: Boolean? = null)
data class NoteRequest(val author: String = "operator", val content: String)

object IncidentWorkflow {
    private val transitions = mapOf(
        "open" to setOf("investigating", "closed"),
        "investigating" to setOf("open", "resolved"),
        "resolved" to setOf("investigating", "closed"),
        "closed" to setOf("investigating"),
    )
    fun requireTransition(from: String, to: String) {
        require(from == to || to in transitions[from].orEmpty()) { "invalid_status_transition:$from->$to" }
    }
}

@RestController
@RequestMapping("/api/v1/incidents")
class IncidentController(
    private val jdbc: JdbcTemplate,
    @Value("\${logguard.site-id}") private val siteId: UUID,
) {
    @GetMapping
    fun list(@RequestParam(required = false) status: String?): List<IncidentSummary> {
        require(status == null || status in setOf("open", "investigating", "resolved", "closed")) { "invalid_status" }
        val statusFilter = if (status == null) "" else " AND i.status=?"
        val arguments: Array<Any> = if (status == null) arrayOf(siteId) else arrayOf(siteId, status)
        return jdbc.query(
            """SELECT i.id,i.title,i.type,i.severity,i.status,i.opened_at,i.last_signal_at,count(s.signal_id),i.false_positive
               FROM incidents i LEFT JOIN incident_signals s ON s.incident_id=i.id
               WHERE i.site_id=?$statusFilter GROUP BY i.id ORDER BY i.opened_at DESC LIMIT 200""",
            { rs, _ -> IncidentSummary(rs.getObject(1, UUID::class.java),rs.getString(2),rs.getString(3),rs.getString(4),
                rs.getString(5),rs.getTimestamp(6).toInstant(),rs.getTimestamp(7).toInstant(),rs.getLong(8),rs.getBoolean(9)) },
            *arguments
        )
    }

    @GetMapping("/{id}")
    fun detail(@PathVariable id: UUID): IncidentDetail {
        val incident = jdbc.query(
            """SELECT i.id,i.title,i.type,i.severity,i.status,i.opened_at,i.last_signal_at,count(s.signal_id),i.false_positive
               FROM incidents i LEFT JOIN incident_signals s ON s.incident_id=i.id
               WHERE i.site_id=? AND i.id=? GROUP BY i.id""",
            { rs, _ -> IncidentSummary(rs.getObject(1, UUID::class.java),rs.getString(2),rs.getString(3),rs.getString(4),
                rs.getString(5),rs.getTimestamp(6).toInstant(),rs.getTimestamp(7).toInstant(),rs.getLong(8),rs.getBoolean(9)) },
            siteId, id
        ).firstOrNull() ?: throw IncidentNotFound()
        val signals = jdbc.query(
            """SELECT d.id,d.detector_key,d.detector_version,d.bucket_start,d.observed,d.baseline,d.threshold,d.severity,d.reason
               FROM detection_signals d JOIN incident_signals s ON s.signal_id=d.id
               WHERE s.incident_id=? ORDER BY d.bucket_start""",
            { rs, _ -> SignalView(rs.getObject(1, UUID::class.java),rs.getString(2),rs.getString(3),rs.getTimestamp(4).toInstant(),
                rs.getDouble(5),rs.getObject(6)?.let { rs.getDouble(6) },rs.getDouble(7),rs.getString(8),rs.getString(9)) }, id
        )
        val notes = jdbc.query(
            "SELECT id,author,content,created_at FROM incident_notes WHERE incident_id=? ORDER BY created_at",
            { rs, _ -> IncidentNoteView(rs.getObject(1,UUID::class.java),rs.getString(2),rs.getString(3),rs.getTimestamp(4).toInstant()) }, id
        )
        val history = jdbc.query(
            "SELECT from_status,to_status,changed_by,changed_at FROM incident_status_history WHERE incident_id=? ORDER BY changed_at,id",
            { rs, _ -> StatusHistoryView(rs.getString(1),rs.getString(2),rs.getString(3),rs.getTimestamp(4).toInstant()) }, id
        )
        return IncidentDetail(incident, signals, notes, history)
    }

    @PatchMapping("/{id}/status")
    @Transactional
    fun updateStatus(@PathVariable id: UUID, @RequestBody request: StatusUpdateRequest): IncidentDetail {
        require(request.changedBy.isNotBlank() && request.changedBy.length <= 120) { "invalid_changed_by" }
        val current = jdbc.query(
            "SELECT status FROM incidents WHERE site_id=? AND id=? FOR UPDATE",
            { rs, _ -> rs.getString(1) }, siteId, id
        ).firstOrNull() ?: throw IncidentNotFound()
        IncidentWorkflow.requireTransition(current, request.status)
        jdbc.update(
            """UPDATE incidents SET status=?,false_positive=COALESCE(?,false_positive),
               closed_at=CASE WHEN ?='closed' THEN now() ELSE NULL END WHERE site_id=? AND id=?""",
            request.status, request.falsePositive, request.status, siteId, id
        )
        if (current != request.status) jdbc.update(
            "INSERT INTO incident_status_history(incident_id,from_status,to_status,changed_by) VALUES (?,?,?,?)",
            id, current, request.status, request.changedBy
        )
        return detail(id)
    }

    @PostMapping("/{id}/notes")
    @Transactional
    fun addNote(@PathVariable id: UUID, @RequestBody request: NoteRequest): IncidentNoteView {
        require(request.author.isNotBlank() && request.author.length <= 120) { "invalid_author" }
        require(request.content.isNotBlank() && request.content.length <= 4000) { "invalid_note" }
        val exists = jdbc.queryForObject("SELECT count(*) FROM incidents WHERE site_id=? AND id=?", Long::class.java, siteId, id) ?: 0
        if (exists == 0L) throw IncidentNotFound()
        return jdbc.queryForObject(
            """INSERT INTO incident_notes(incident_id,author,content) VALUES (?,?,?)
               RETURNING id,author,content,created_at""",
            { rs, _ -> IncidentNoteView(rs.getObject(1,UUID::class.java),rs.getString(2),rs.getString(3),rs.getTimestamp(4).toInstant()) },
            id, request.author, request.content
        )!!
    }
}

@org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.NOT_FOUND)
class IncidentNotFound : RuntimeException("incident_not_found")

