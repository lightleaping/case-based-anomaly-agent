package dev.logguard.api

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpHeaders
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.*
import org.springframework.web.client.RestClient
import java.time.Instant
import java.time.Duration
import java.net.http.HttpClient
import java.sql.Timestamp
import java.util.UUID

data class CauseCandidate(val title: String, val evidenceIds: List<String>, val confidence: String)
data class GenerativeOutput(
    val observationSummary: String,
    val causeCandidates: List<CauseCandidate>,
    val uncertainty: String,
    val additionalChecks: List<String>,
    val manualActions: List<String>,
)
data class AnalysisView(
    val id: UUID, val incidentId: UUID, val modelName: String, val promptVersion: String,
    val evidenceIds: List<String>, val output: GenerativeOutput?, val validationStatus: String,
    val validationErrors: List<String>, val createdAt: Instant,
)

object GenerativeOutputValidator {
    private val definitive = Regex("(?i)(확실한 원인|원인은 .{0,40}(이다|입니다)|반드시|confirmed root cause|definitely caused)")
    fun validate(output: GenerativeOutput, allowedEvidence: Set<String>): List<String> = buildList {
        if (output.observationSummary.isBlank()) add("observation_summary_empty")
        if (output.causeCandidates.size > 3) add("too_many_cause_candidates")
        output.causeCandidates.forEachIndexed { index, candidate ->
            if (candidate.title.isBlank()) add("candidate_${index}_title_empty")
            if (candidate.confidence !in setOf("low", "medium")) add("candidate_${index}_invalid_confidence")
            if (candidate.evidenceIds.isEmpty()) add("candidate_${index}_missing_evidence")
            val unknown = candidate.evidenceIds.toSet() - allowedEvidence
            if (unknown.isNotEmpty()) add("candidate_${index}_unknown_evidence:${unknown.sorted().joinToString(",")}")
        }
        val allText = listOf(output.observationSummary, output.uncertainty) +
            output.causeCandidates.map { it.title } + output.additionalChecks + output.manualActions
        if (allText.any(definitive::containsMatchIn)) add("definitive_diagnosis_forbidden")
        if (output.uncertainty.isBlank()) add("uncertainty_empty")
    }
}

@Component
class GenerativeAiProvider(
    builder: RestClient.Builder,
    private val objectMapper: ObjectMapper,
    @Value("\${logguard.generative-ai.enabled}") val enabled: Boolean,
    @Value("\${logguard.generative-ai.base-url}") baseUrl: String,
    @Value("\${logguard.generative-ai.api-key}") private val apiKey: String,
    @Value("\${logguard.generative-ai.model}") val model: String,
    @Value("\${logguard.generative-ai.timeout-ms}") timeoutMs: Long,
) {
    private val client = builder.clone().baseUrl(baseUrl).requestFactory(
        JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofMillis(timeoutMs.coerceAtMost(5_000))).build())
            .apply { setReadTimeout(Duration.ofMillis(timeoutMs)) }
    ).build()

    fun generate(context: Map<String, Any?>, previousErrors: List<String> = emptyList()): GenerativeOutput {
        check(enabled && apiKey.isNotBlank()) { "generative_ai_disabled" }
        val instruction = """당신은 웹 운영 사건 조사 보조자다. 제공된 관측만 사용한다.
원인을 확정하지 말고 후보와 불확실성을 구분한다. 모든 원인 후보는 evidence_ids의 실제 ID를 하나 이상 인용한다.
비밀값을 추정하거나 복원하지 않는다.${if (previousErrors.isEmpty()) "" else " 이전 출력 오류: ${previousErrors.joinToString()}"}"""
        val body = mapOf(
            "model" to model,
            "messages" to listOf(mapOf("role" to "system", "content" to instruction),
                mapOf("role" to "user", "content" to objectMapper.writeValueAsString(context))),
            "response_format" to mapOf("type" to "json_schema", "json_schema" to mapOf(
                "name" to "incident_analysis", "strict" to true, "schema" to outputSchema())),
        )
        val response = client.post().uri("/chat/completions")
            .header(HttpHeaders.AUTHORIZATION, "Bearer $apiKey").body(body).retrieve().body(JsonNode::class.java)
            ?: error("empty_generative_ai_response")
        val content = response.path("choices").path(0).path("message").path("content").asText()
        check(content.isNotBlank()) { "missing_generative_ai_content" }
        return objectMapper.readValue(content, GenerativeOutput::class.java)
    }

    private fun outputSchema(): Map<String, Any> = mapOf(
        "type" to "object", "additionalProperties" to false,
        "required" to listOf("observation_summary","cause_candidates","uncertainty","additional_checks","manual_actions"),
        "properties" to mapOf(
            "observation_summary" to mapOf("type" to "string"),
            "cause_candidates" to mapOf("type" to "array", "maxItems" to 3, "items" to mapOf(
                "type" to "object", "additionalProperties" to false,
                "required" to listOf("title","evidence_ids","confidence"),
                "properties" to mapOf("title" to mapOf("type" to "string"),
                    "evidence_ids" to mapOf("type" to "array", "minItems" to 1, "items" to mapOf("type" to "string")),
                    "confidence" to mapOf("type" to "string", "enum" to listOf("low","medium"))))),
            "uncertainty" to mapOf("type" to "string"),
            "additional_checks" to mapOf("type" to "array", "items" to mapOf("type" to "string")),
            "manual_actions" to mapOf("type" to "array", "items" to mapOf("type" to "string")),
        )
    )
}

@Service
class GenerativeAnalysisService(
    private val jdbc: JdbcTemplate,
    private val provider: GenerativeAiProvider,
    private val objectMapper: ObjectMapper,
    @Value("\${logguard.site-id}") private val siteId: UUID,
) {
    @Transactional
    fun analyze(incidentId: UUID): AnalysisView {
        val incident = jdbc.query(
            "SELECT title,type,severity,status,opened_at,last_signal_at FROM incidents WHERE id=? AND site_id=?",
            { rs, _ -> mapOf("title" to rs.getString(1),"type" to rs.getString(2),"severity" to rs.getString(3),
                "status" to rs.getString(4),"opened_at" to rs.getTimestamp(5).toInstant(),"last_signal_at" to rs.getTimestamp(6).toInstant()) },
            incidentId, siteId
        ).firstOrNull() ?: throw IncidentNotFound()
        val signals = jdbc.query(
            """SELECT d.id,d.detector_key,d.observed,d.threshold,d.reason FROM detection_signals d
               JOIN incident_signals s ON s.signal_id=d.id WHERE s.incident_id=? ORDER BY d.bucket_start""",
            { rs, _ -> mapOf("id" to rs.getObject(1,UUID::class.java).toString(),"detector" to rs.getString(2),
                "observed" to rs.getDouble(3),"threshold" to rs.getDouble(4),"reason" to rs.getString(5)) }, incidentId
        )
        val logs = jdbc.query(
            """SELECT event_id,occurred_at,method,path,status,duration_ms FROM log_events
               WHERE site_id=? AND occurred_at BETWEEN CAST(? AS timestamptz) - interval '5 minutes'
                   AND CAST(? AS timestamptz) + interval '5 minutes'
               ORDER BY (CASE WHEN status>=500 THEN 0 ELSE 1 END),duration_ms DESC LIMIT 20""",
            { rs, _ -> mapOf("id" to rs.getObject(1,UUID::class.java).toString(),"occurred_at" to rs.getTimestamp(2).toInstant(),
                "method" to rs.getString(3),"path" to rs.getString(4),"status" to rs.getInt(5),"duration_ms" to rs.getDouble(6)) },
            siteId, Timestamp.from(incident["opened_at"] as Instant), Timestamp.from(incident["last_signal_at"] as Instant)
        )
        val evidenceIds = (signals.map { it["id"].toString() } + logs.map { it["id"].toString() }).toSet()
        val context = mapOf("incident" to incident, "signals" to signals, "representative_logs" to logs,
            "allowed_evidence_ids" to evidenceIds.sorted())
        if (!provider.enabled) return save(incidentId, evidenceIds, null, "disabled", listOf("generative_ai_disabled"))
        var output: GenerativeOutput? = null
        var errors: List<String> = emptyList()
        repeat(2) {
            try {
                output = provider.generate(context, errors)
                errors = GenerativeOutputValidator.validate(output!!, evidenceIds)
                if (errors.isEmpty()) return save(incidentId, evidenceIds, output, "valid", emptyList())
            } catch (error: Exception) {
                errors = listOf("provider_error:${error.javaClass.simpleName}")
            }
        }
        return save(incidentId, evidenceIds, null, "insufficient_evidence", errors)
    }

    fun latest(incidentId: UUID): AnalysisView? = jdbc.query(
        """SELECT id,incident_id,model_name,prompt_version,evidence_ids,output,validation_status,validation_errors,created_at
           FROM ai_incident_analyses WHERE incident_id=? ORDER BY created_at DESC LIMIT 1""",
        { rs, _ -> toView(rs) }, incidentId
    ).firstOrNull()

    private fun save(incidentId: UUID, evidenceIds: Set<String>, output: GenerativeOutput?, status: String, errors: List<String>): AnalysisView =
        jdbc.queryForObject(
            """INSERT INTO ai_incident_analyses(incident_id,model_name,prompt_version,evidence_ids,output,validation_status,validation_errors)
               VALUES (?,?,?,CAST(? AS jsonb),CAST(? AS jsonb),?,CAST(? AS jsonb))
               RETURNING id,incident_id,model_name,prompt_version,evidence_ids,output,validation_status,validation_errors,created_at""",
            { rs, _ -> toView(rs) }, incidentId, provider.model, "incident-analysis-v1",
            objectMapper.writeValueAsString(evidenceIds.sorted()), output?.let(objectMapper::writeValueAsString), status,
            objectMapper.writeValueAsString(errors)
        )!!

    private fun toView(rs: java.sql.ResultSet): AnalysisView {
        val evidence: List<String> = objectMapper.readValue(rs.getString(5), objectMapper.typeFactory.constructCollectionType(List::class.java,String::class.java))
        val output = rs.getString(6)?.let { objectMapper.readValue(it,GenerativeOutput::class.java) }
        val errors: List<String> = objectMapper.readValue(rs.getString(8), objectMapper.typeFactory.constructCollectionType(List::class.java,String::class.java))
        return AnalysisView(rs.getObject(1,UUID::class.java),rs.getObject(2,UUID::class.java),rs.getString(3),rs.getString(4),
            evidence,output,rs.getString(7),errors,rs.getTimestamp(9).toInstant())
    }
}

@RestController
@RequestMapping("/api/v1/incidents/{incidentId}/analysis")
class GenerativeAnalysisController(private val service: GenerativeAnalysisService) {
    @PostMapping fun analyze(@PathVariable incidentId: UUID) = service.analyze(incidentId)
    @GetMapping fun latest(@PathVariable incidentId: UUID) = service.latest(incidentId)
}

