package dev.logguard.api

import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.sql.Timestamp
import java.util.UUID

data class LogView(
    val eventId: UUID, val occurredAt: Instant, val method: String, val path: String, val status: Int,
    val durationMs: Double, val requestId: String?, val upstream: String?,
)
data class LogPage(val items: List<LogView>, val page: Int, val size: Int, val total: Long)

@RestController
@RequestMapping("/api/v1/logs")
class LogController(
    private val jdbc: JdbcTemplate,
    @Value("\${logguard.site-id}") private val siteId: UUID,
) {
    @GetMapping
    fun search(
        @RequestParam(required = false) from: Instant?, @RequestParam(required = false) to: Instant?,
        @RequestParam(required = false) status: Int?, @RequestParam(required = false) path: String?,
        @RequestParam(required = false) minDurationMs: Double?, @RequestParam(required = false) requestId: String?,
        @RequestParam(defaultValue = "0") page: Int, @RequestParam(defaultValue = "50") size: Int,
    ): LogPage {
        require(page >= 0 && size in 1..200) { "invalid_page" }
        require(status == null || status in 100..599) { "invalid_status" }
        require(minDurationMs == null || minDurationMs >= 0) { "invalid_duration" }
        val start = from ?: Instant.now().minusSeconds(3600)
        val end = to ?: Instant.now()
        require(!end.isBefore(start) && end.epochSecond - start.epochSecond <= 7 * 86_400) { "invalid_time_range" }
        val conditions = mutableListOf("site_id=?", "occurred_at>=?", "occurred_at<=?")
        val arguments = mutableListOf<Any>(siteId, Timestamp.from(start), Timestamp.from(end))
        if (status != null) { conditions += "status=?"; arguments += status }
        if (!path.isNullOrBlank()) { conditions += "path LIKE ?"; arguments += "${path.take(2048)}%" }
        if (minDurationMs != null) { conditions += "duration_ms>=?"; arguments += minDurationMs }
        if (!requestId.isNullOrBlank()) { conditions += "request_id=?"; arguments += requestId.take(128) }
        val where = conditions.joinToString(" AND ")
        val total = jdbc.queryForObject("SELECT count(*) FROM log_events WHERE $where", Long::class.java, *arguments.toTypedArray()) ?: 0
        val rows = jdbc.query(
            """SELECT event_id,occurred_at,method,path,status,duration_ms,request_id,upstream
               FROM log_events WHERE $where ORDER BY occurred_at DESC,event_id LIMIT ? OFFSET ?""",
            { rs, _ -> LogView(rs.getObject(1,UUID::class.java),rs.getTimestamp(2).toInstant(),rs.getString(3),rs.getString(4),
                rs.getInt(5),rs.getDouble(6),rs.getString(7),rs.getString(8)) },
            *(arguments + listOf(size, page * size)).toTypedArray()
        )
        return LogPage(rows, page, size, total)
    }
}

