package dev.logguard.api

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GenerativeOutputValidatorTest {
    @Test fun `valid output requires real evidence and uncertainty`() {
        val output = GenerativeOutput(
            "주문 경로의 5xx 비율과 지연이 함께 증가했습니다.",
            listOf(CauseCandidate("주문 처리 의존성의 응답 이상 가능성",listOf("signal-1","log-1"),"medium")),
            "제공된 액세스 로그만으로 내부 구성요소의 원인을 확정할 수 없습니다.",
            listOf("주문 서비스의 내부 오류 로그를 확인합니다."), listOf("최근 배포와 의존성 상태를 수동 점검합니다."),
        )
        assertTrue(GenerativeOutputValidator.validate(output,setOf("signal-1","log-1")).isEmpty())
    }

    @Test fun `unknown evidence and definitive diagnosis are rejected`() {
        val output = GenerativeOutput(
            "확실한 원인은 데이터베이스입니다.",
            listOf(CauseCandidate("반드시 데이터베이스 장애",listOf("invented"),"high")),
            "없음", emptyList(), emptyList(),
        )
        val errors = GenerativeOutputValidator.validate(output,setOf("signal-1"))
        assertTrue(errors.any { it.contains("unknown_evidence") })
        assertTrue("definitive_diagnosis_forbidden" in errors)
        assertTrue(errors.any { it.contains("invalid_confidence") })
    }
}

