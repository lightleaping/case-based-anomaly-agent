package dev.logguard.api

import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import java.time.Instant
import java.sql.Timestamp
import java.util.UUID

@Service
class AggregationService(
    private val jdbc: JdbcTemplate,
    private val realtime: RealtimeMetrics,
    private val detection: DetectionOrchestrator,
    @Value("\${logguard.site-id}") private val siteId: UUID,
) {
    @Volatile private var lastAnalyzedBucket: Instant? = null

    @Scheduled(fixedDelay = 10_000, initialDelay = 2_000)
    fun aggregate() {
        aggregateResolution(10)
        val writtenMinutes = aggregateResolution(60)
        if (writtenMinutes > 0) latestMinute()?.let { bucket ->
            realtime.publish(OverviewPoint(bucket.bucketStart, bucket.requestCount, bucket.error5xxCount, bucket.durationP95Ms))
            if (bucket.bucketStart != lastAnalyzedBucket && detection.analyze(bucket)) {
                lastAnalyzedBucket = bucket.bucketStart
            }
        }
    }

    @Scheduled(fixedDelay = 15_000, initialDelay = 15_000)
    fun heartbeat() = realtime.heartbeat()

    internal fun aggregateResolution(bucketSeconds: Int): Int {
        require(bucketSeconds == 10 || bucketSeconds == 60)
        val startedAt = Instant.now()
        val runId = jdbc.queryForObject(
            "INSERT INTO aggregation_runs(site_id,bucket_seconds,started_at,status) VALUES (?,?,?,'running') RETURNING id",
            Long::class.java, siteId, bucketSeconds, Timestamp.from(startedAt)
        )!!
        return try {
            val written = jdbc.update(
                """INSERT INTO metric_buckets(
                       site_id,bucket_start,bucket_seconds,path_group,request_count,error_4xx_count,error_5xx_count,
                       duration_mean_ms,duration_p50_ms,duration_p95_ms,duration_p99_ms,unique_path_count,
                       collector_lag_seconds,missing_rate,updated_at)
                   SELECT site_id,
                          to_timestamp(floor(extract(epoch from occurred_at) / ?) * ?), ?, '*',
                          count(*), count(*) FILTER (WHERE status BETWEEN 400 AND 499),
                          count(*) FILTER (WHERE status >= 500), avg(duration_ms),
                          percentile_cont(0.50) WITHIN GROUP (ORDER BY duration_ms),
                          percentile_cont(0.95) WITHIN GROUP (ORDER BY duration_ms),
                          percentile_cont(0.99) WITHIN GROUP (ORDER BY duration_ms),count(DISTINCT path),
                          COALESCE((SELECT max(lag_seconds) FROM collectors c WHERE c.site_id=?),0),0,now()
                   FROM log_events
                   WHERE site_id=? AND occurred_at >= now() - interval '5 minutes'
                   GROUP BY site_id, 2
                   ON CONFLICT(site_id,bucket_start,bucket_seconds,path_group) DO UPDATE SET
                     request_count=excluded.request_count,error_4xx_count=excluded.error_4xx_count,
                     error_5xx_count=excluded.error_5xx_count,duration_mean_ms=excluded.duration_mean_ms,
                     duration_p50_ms=excluded.duration_p50_ms,duration_p95_ms=excluded.duration_p95_ms,
                     duration_p99_ms=excluded.duration_p99_ms,unique_path_count=excluded.unique_path_count,
                     collector_lag_seconds=excluded.collector_lag_seconds,missing_rate=excluded.missing_rate,updated_at=now()""",
                bucketSeconds, bucketSeconds, bucketSeconds, siteId, siteId
            )
            jdbc.update(
                "UPDATE aggregation_runs SET completed_at=now(),buckets_written=?,status='completed' WHERE id=?",
                written, runId
            )
            written
        } catch (error: Exception) {
            jdbc.update(
                "UPDATE aggregation_runs SET completed_at=now(),status='failed',error_message=? WHERE id=?",
                (error.message ?: error.javaClass.simpleName).take(512), runId
            )
            throw error
        }
    }

    private fun latestMinute(): MetricFeatures? = jdbc.query(
        """SELECT bucket_start,request_count,error_4xx_count,error_5xx_count,duration_mean_ms,
                  duration_p50_ms,duration_p95_ms,duration_p99_ms,unique_path_count,collector_lag_seconds,missing_rate
           FROM metric_buckets WHERE site_id=? AND bucket_seconds=60 AND path_group='*'
             AND bucket_start < date_trunc('minute', now())
           ORDER BY bucket_start DESC LIMIT 1""",
        { rs, _ -> MetricFeatures(rs.getTimestamp(1).toInstant(),rs.getLong(2),rs.getLong(3),rs.getLong(4),
            rs.getDouble(5),rs.getDouble(6),rs.getDouble(7),rs.getDouble(8),rs.getLong(9),rs.getDouble(10),rs.getDouble(11)) },
        siteId
    ).firstOrNull()
}

