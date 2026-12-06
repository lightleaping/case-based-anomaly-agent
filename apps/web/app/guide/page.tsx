import Link from "next/link";

export default async function Guide({searchParams}:{searchParams:Promise<{incidentId?:string}>}){const {incidentId}=await searchParams;const backHref=incidentId?`/incidents/${encodeURIComponent(incidentId)}`:"/incidents";return <main><header><div><span className="eyebrow">LOGGUARD GUIDE</span><h1>사건 화면 이해하기</h1><Link href={backHref}>← 이전 화면</Link></div></header>
  <section className="panel" id="scope"><h2>사건별 기록 범위</h2><p>상태 변경 이력, 조사 메모, 탐지 신호와 보고서는 현재 사건 ID에만 연결됩니다. 다른 사건의 기록과 섞이지 않습니다.</p></section>
  <section className="panel" id="evidence"><h2>탐지 근거 읽는 법</h2><p><strong>관측값</strong>은 실제로 측정한 값이고 <strong>판정 기준</strong>은 경고를 결정하는 기준입니다. 관측값이 기준을 넘은 핵심 신호는 붉은색으로 강조됩니다.</p><ul><li>서버 오류율 증가: 같은 시간대에 5xx 응답이 비정상적으로 많았습니다.</li><li>응답 지연 증가: 사용자가 기다린 시간이 기준보다 길었습니다.</li><li>평소와 다른 복합 패턴: 요청량·오류율·지연을 함께 비교했을 때 정상 학습 패턴과 달랐습니다.</li></ul></section>
  <section className="panel" id="logs"><h2>대표 로그 읽는 법</h2><p>사건 시간대의 모든 로그가 아니라 조사에 도움이 되는 일부를 뽑아 보여줍니다. 5xx는 붉은색, 2초 이상 고지연은 주황색으로 강조됩니다. Request ID를 이용하면 같은 요청을 다른 시스템 로그에서도 추적할 수 있습니다.</p></section>
  <section className="panel" id="workflow"><h2>상태와 메모</h2><p>open은 새 사건, investigating은 조사 중, resolved는 해결 확인 중, closed는 종료를 뜻합니다. <code>codex-verification</code>은 자동 기능 시험에서 만든 검증 메모이며 실제 장애 원인 결론이 아닙니다.</p></section>
  <section className="panel" id="report"><h2>보고서</h2><p>보고서는 생성 시점의 불변 스냅샷입니다. 사건을 나중에 수정해도 이전 버전은 바뀌지 않으며 새 내용은 다음 버전에만 들어갑니다.</p></section>
  </main>}
