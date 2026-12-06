package dev.logguard.api

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.annotation.JsonProperty
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.client.RestClient
import java.net.http.HttpClient
import java.time.Duration
import java.time.Instant
import java.sql.Timestamp
import java.util.UUID

data class AiFeatureVector(
    val requestCount: Long,
    @get:JsonProperty("rate_2xx") val rate2xx: Double,
    @get:JsonProperty("rate_4xx") val rate4xx: Double,
    @get:JsonProperty("rate_5xx") val rate5xx: Double,
    val durationMeanMs: Double, val durationP50Ms: Double, val durationP95Ms: Double, val durationP99Ms: Double,
    val uniquePathCount: Long, val collectorLagSeconds: Double, val missingRate: Double,
)
data class AiInferenceRequest(
    val schemaVersion: String = "metric-features/v1", val siteId: UUID, val bucketStart: Instant,
    val bucketSeconds: Int = 60, val features: AiFeatureVector,
)
data class AiModelResult(
    val model: String, val modelVersion: String, val anomalyScore: Double, val threshold: Double,
    val isAnomaly: Boolean, val latencyMs: Double, val featureSnapshotHash: String,
)
data class AiInferenceResponse(val schemaVersion: String, val siteId: UUID, val bucketStart: Instant, val results: List<AiModelResult>)

@Configuration
class AiHttpConfiguration {
    @Bean
    fun aiRestClient(
        builder: RestClient.Builder,
        @Value("\${logguard.ai.base-url}") baseUrl: String,
        @Value("\${logguard.ai.connect-timeout-ms}") connectTimeoutMs: Long,
        @Value("\${logguard.ai.read-timeout-ms}") readTimeoutMs: Long,
    ): RestClient {
        val http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(connectTimeoutMs)).build()
        val requestFactory = JdkClientHttpRequestFactory(http).apply { setReadTimeout(Duration.ofMillis(readTimeoutMs)) }
        return builder.clone().baseUrl(baseUrl).requestFactory(requestFactory).build()
    }
}

@Component
class AiInferenceClient(private val client: RestClient) {
    fun infer(request: AiInferenceRequest): AiInferenceResponse = client.post().uri("/v1/inference")
        .body(request).retrieve().body(AiInferenceResponse::class.java)
        ?: error("AI service returned an empty response")
}

class AiCircuitBreaker(
    private val maxFailures: Int,
    private val openDuration: Duration,
    private val now: () -> Instant = Instant::now,
) {
    private var failures = 0
    private var openUntil: Instant? = null

    @Synchronized fun allowsRequest(): Boolean {
        val until = openUntil ?: return true
        if (!now().isBefore(until)) { failures = 0; openUntil = null; return true }
        return false
    }
    @Synchronized fun recordSuccess() { failures = 0; openUntil = null }
    @Synchronized fun recordFailure() {
        failures++
        if (failures >= maxFailures) openUntil = now().plus(openDuration)
    }
}

data class RuleFinding(
    val key: String, val observed: Double, val threshold: Double, val severity: String, val reason: String,
)

object RuleDetector {
    fun evaluate(bucket: MetricFeatures): List<RuleFinding> = buildList {
        if (bucket.requestCount >= 20 && bucket.rate5xx > .10)
            add(RuleFinding("rule.5xx_rate", bucket.rate5xx, .10, "danger", "5xx 비율이 10%를 초과했습니다."))
        if (bucket.requestCount >= 5 && bucket.durationP95Ms > 2_000)
            add(RuleFinding("rule.p95_latency", bucket.durationP95Ms, 2_000.0, "warning", "p95 응답시간이 2초를 초과했습니다."))
        if (bucket.collectorLagSeconds > 30)
            add(RuleFinding("rule.collector_lag", bucket.collectorLagSeconds, 30.0, "warning", "수집 지연이 30초를 초과했습니다."))
        if (bucket.missingRate > .20)
            add(RuleFinding("rule.missing_rate", bucket.missingRate, .20, "warning", "데이터 누락률이 20%를 초과했습니다."))
    }
}

@Service
class DetectionOrchestrator(
    private val client: AiInferenceClient,
    private val store: DetectionStore,
    @Value("\${logguard.site-id}") private val siteId: UUID,
    @Value("\${logguard.ai.circuit-failures}") circuitFailures: Int,
    @Value("\${logguard.ai.circuit-open-seconds}") circuitOpenSeconds: Long,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val circuit = AiCircuitBreaker(circuitFailures, Duration.ofSeconds(circuitOpenSeconds))

    fun analyze(bucket: MetricFeatures): Boolean {
        RuleDetector.evaluate(bucket).forEach { store.saveRuleSignal(siteId, bucket, it) }
        if (!circuit.allowsRequest()) return false
        val features = bucket.toAiFeatures()
        try {
            val response = client.infer(AiInferenceRequest(siteId = siteId, bucketStart = bucket.bucketStart, features = features))
            response.results.forEach { store.saveAiInference(siteId, bucket, features, it) }
            circuit.recordSuccess()
            return true
        } catch (error: Exception) {
            circuit.recordFailure()
            log.warn("AI inference unavailable for bucket {}: {}", bucket.bucketStart, error.message)
            return false
        }
    }
}

private fun MetricFeatures.toAiFeatures() = AiFeatureVector(
    requestCount, rate2xx, rate4xx, rate5xx, durationMeanMs, durationP50Ms, durationP95Ms,
    durationP99Ms, uniquePathCount, collectorLagSeconds, missingRate,
)

@Service
class DetectionStore(
    private val jdbc: JdbcTemplate,
    private val transactions: TransactionTemplate,
    private val objectMapper: ObjectMapper,
) {
    fun saveAiInference(siteId: UUID, bucket: MetricFeatures, features: AiFeatureVector, result: AiModelResult) {
        transactions.executeWithoutResult {
            val modelId = jdbc.queryForObject(
                """INSERT INTO ai_models(name,version,feature_schema_version,status) VALUES (?,?,'metric-features/v1',?)
                   ON CONFLICT(name,version) DO UPDATE SET last_seen_at=now() RETURNING id""",
                UUID::class.java, result.model, result.modelVersion,
                if (result.model == "isolation_forest") "primary" else "shadow"
            )!!
            val evidence = objectMapper.writeValueAsString(features)
            jdbc.update(
                """INSERT INTO ai_inferences(site_id,model_id,bucket_start,anomaly_score,threshold,is_anomaly,
                       feature_snapshot,feature_snapshot_hash,latency_ms) VALUES (?,?,?,?,?,?,CAST(? AS jsonb),?,?)
                   ON CONFLICT(site_id,model_id,bucket_start) DO UPDATE SET anomaly_score=excluded.anomaly_score,
                     threshold=excluded.threshold,is_anomaly=excluded.is_anomaly,feature_snapshot=excluded.feature_snapshot,
                     feature_snapshot_hash=excluded.feature_snapshot_hash,latency_ms=excluded.latency_ms,created_at=now()""",
                siteId, modelId, Timestamp.from(bucket.bucketStart), result.anomalyScore, result.threshold, result.isAnomaly,
                evidence, result.featureSnapshotHash, result.latencyMs
            )
            if (result.isAnomaly) {
                val severity = if (result.threshold > 0 && result.anomalyScore >= result.threshold * 1.5) "danger" else "warning"
                val signalId = upsertSignal(siteId, "ai.${result.model}", result.modelVersion, bucket.bucketStart,
                    result.anomalyScore, result.threshold, severity, "AI 이상 점수가 모델 임계값을 초과했습니다.", evidence)
                attachIncident(siteId, signalId, "ai_anomaly", "AI 이상 징후 감지", severity, bucket.bucketStart)
            }
        }
    }

    fun saveRuleSignal(siteId: UUID, bucket: MetricFeatures, finding: RuleFinding) {
        transactions.executeWithoutResult {
            val evidence = objectMapper.writeValueAsString(bucket)
            val signalId = upsertSignal(siteId, finding.key, "rules-v1", bucket.bucketStart, finding.observed,
                finding.threshold, finding.severity, finding.reason, evidence)
            attachIncident(siteId, signalId, finding.key, finding.reason, finding.severity, bucket.bucketStart)
        }
    }

    private fun upsertSignal(siteId: UUID, key: String, version: String, bucketStart: Instant, observed: Double,
                             threshold: Double, severity: String, reason: String, evidence: String): UUID =
        jdbc.queryForObject(
            """INSERT INTO detection_signals(site_id,detector_key,detector_version,bucket_start,observed,threshold,severity,reason,evidence)
               VALUES (?,?,?,?,?,?,?,?,CAST(? AS jsonb))
               ON CONFLICT(site_id,detector_key,detector_version,bucket_start) DO UPDATE SET observed=excluded.observed,
                 threshold=excluded.threshold,severity=excluded.severity,reason=excluded.reason,evidence=excluded.evidence
               RETURNING id""",
            UUID::class.java, siteId, key, version, Timestamp.from(bucketStart), observed, threshold, severity, reason, evidence
        )!!

    private fun attachIncident(siteId: UUID, signalId: UUID, type: String, title: String, severity: String, at: Instant) {
        val existing = jdbc.query(
            """SELECT id FROM incidents WHERE site_id=? AND type=? AND status IN ('open','investigating')
               AND last_signal_at >= CAST(? AS timestamptz) - interval '30 minutes'
               ORDER BY last_signal_at DESC LIMIT 1""",
            { rs, _ -> rs.getObject(1, UUID::class.java) }, siteId, type, Timestamp.from(at)
        ).firstOrNull()
        val incidentId = existing ?: jdbc.queryForObject(
            "INSERT INTO incidents(site_id,title,type,severity,status,opened_at,last_signal_at) VALUES (?,?,?,?,'open',?,?) RETURNING id",
            UUID::class.java, siteId, title.take(256), type, severity, Timestamp.from(at), Timestamp.from(at)
        )!!
        if (existing == null) jdbc.update(
            "INSERT INTO incident_status_history(incident_id,from_status,to_status,changed_by,changed_at) VALUES (?,NULL,'open','system',?)",
            incidentId, Timestamp.from(at)
        )
        if (existing != null) jdbc.update(
            """UPDATE incidents SET last_signal_at=?,severity=CASE WHEN severity='danger' OR ?='danger' THEN 'danger' ELSE ? END
               WHERE id=?""", Timestamp.from(at), severity, severity, incidentId
        )
        jdbc.update("INSERT INTO incident_signals(incident_id,signal_id) VALUES (?,?) ON CONFLICT DO NOTHING", incidentId, signalId)
    }
}

