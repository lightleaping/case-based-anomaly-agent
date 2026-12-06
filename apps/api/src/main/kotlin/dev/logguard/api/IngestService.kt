package dev.logguard.api

import org.springframework.beans.factory.annotation.Value
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.sql.Timestamp
import java.util.UUID

@Service
class IngestService(
    private val jdbc: JdbcTemplate,
    @Value("\${logguard.site-id}") private val siteId: UUID,
    @Value("\${logguard.ingest-key}") private val configuredKey: String,
    @Value("\${logguard.ingest-key-salt}") private val salt: String,
) {
    fun authenticate(presented: String?): Boolean {
        if (presented == null) return false
        return MessageDigest.isEqual(hash(configuredKey), hash(presented))
    }

    private fun hash(value: String) = MessageDigest.getInstance("SHA-256").digest((salt + value).toByteArray())

    @Transactional
    fun ingest(batch: IngestBatchRequest): IngestBatchResponse {
        require(batch.events.none { it.occurredAt.isAfter(Instant.now().plusSeconds(300)) }) { "future_event" }
        val previous = jdbc.query(
            "SELECT accepted_count, duplicate_count FROM ingest_batches WHERE site_id=? AND batch_id=?",
            { rs, _ -> rs.getInt(1) to rs.getInt(2) }, siteId, batch.batchId
        ).firstOrNull()
        if (previous != null) return IngestBatchResponse(batch.batchId, previous.first, previous.second)

        var accepted = 0
        var duplicates = 0
        batch.events.forEach { event ->
            val changed = jdbc.update(
                """INSERT INTO log_events(site_id,event_id,occurred_at,method,path,status,duration_ms,bytes_sent,client_ip_hash,user_agent,request_id,upstream)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(site_id,event_id) DO NOTHING""",
                siteId, event.eventId, Timestamp.from(event.occurredAt), event.method, event.path, event.status,
                event.durationMs, event.bytesSent, event.clientIpHash, event.userAgent, event.requestId, event.upstream
            )
            if (changed == 1) accepted++ else duplicates++
        }
        val newest = batch.events.maxOf { it.occurredAt }
        val lag = Duration.between(newest, Instant.now()).toMillis().coerceAtLeast(0) / 1000.0
        jdbc.update(
            """INSERT INTO collectors(site_id,id,version,last_seen_at,lag_seconds) VALUES (?,?,?,?,?)
                ON CONFLICT(site_id,id) DO UPDATE SET version=excluded.version,last_seen_at=excluded.last_seen_at,lag_seconds=excluded.lag_seconds""",
            siteId, batch.collectorId, batch.collectorVersion, Timestamp.from(Instant.now()), lag
        )
        jdbc.update(
            "INSERT INTO ingest_batches(site_id,batch_id,collector_id,accepted_count,duplicate_count) VALUES (?,?,?,?,?)",
            siteId, batch.batchId, batch.collectorId, accepted, duplicates
        )
        return IngestBatchResponse(batch.batchId, accepted, duplicates)
    }

    fun overview(minutes: Int): List<OverviewPoint> = jdbc.query(
        """SELECT bucket_start,request_count,error_5xx_count,duration_p95_ms
           FROM metric_buckets
           WHERE site_id=? AND bucket_seconds=60 AND path_group='*'
             AND bucket_start >= now() - (? * interval '1 minute')
           ORDER BY bucket_start""",
        { rs, _ -> OverviewPoint(rs.getTimestamp(1).toInstant(), rs.getLong(2), rs.getLong(3), rs.getDouble(4)) },
        siteId, minutes
    )
}

