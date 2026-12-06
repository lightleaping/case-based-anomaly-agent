export function detectorName(key:unknown):string {
  const value=String(key??"");
  if(value.includes("5xx")||value.includes("error_rate")) return "서버 오류율 증가";
  if(value.includes("latency")) return "응답 지연 증가";
  if(value.includes("collector")||value.includes("ingest")) return "로그 수집 지연";
  if(value.includes("autoencoder")) return "평소와 다른 복합 패턴 (Autoencoder)";
  if(value.includes("isolation")) return "평소 범위에서 벗어난 패턴 (Isolation Forest)";
  return value.replaceAll("_"," ");
}

export function reasonText(reason:unknown,key:unknown):string {
  const raw=String(reason??"");
  if(raw.includes("5xx")||String(key).includes("5xx")||String(key).includes("error_rate")) return "같은 시간대에 서버 오류 응답 비율이 허용 기준보다 높았습니다.";
  if(raw.toLowerCase().includes("latency")||String(key).includes("latency")) return "사용자가 기다린 응답 시간이 평소 허용 기준보다 길었습니다.";
  if(String(key).includes("autoencoder")) return "요청량·오류율·응답시간을 함께 보았을 때 정상 학습 패턴과 차이가 컸습니다.";
  if(String(key).includes("isolation")) return "여러 운영 지표의 조합이 평소 관측 범위에서 벗어났습니다.";
  if(String(key).includes("collector")||String(key).includes("ingest")) return "로그가 발생한 시각과 시스템에 도착한 시각의 차이가 기준보다 컸습니다.";
  return raw||"탐지기가 정상 범위를 벗어난 값으로 판단했습니다.";
}

export function isImportantSignal(observed:unknown,threshold:unknown):boolean {
  return Number(observed)>=Number(threshold);
}

export function logImportance(status:unknown,duration:unknown):"critical"|"warning"|"" {
  if(Number(status)>=500) return "critical";
  if(Number(duration)>=2000) return "warning";
  return "";
}
