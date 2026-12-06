import {createServer} from "node:http";

const incidentId="10000000-0000-0000-0000-000000000001";
const signals=Array.from({length:24},(_,i)=>({
  id:`signal-${i+1}`,detector_key:i%3===0?"rule:error_rate":"isolation_forest",
  detector_version:i%3===0?"rules-v1":"iforest-v3",bucket_start:new Date(Date.UTC(2026,11,1,10,i)).toISOString(),
  observed:Number((.72+i/100).toFixed(2)),baseline:.18,threshold:.7,severity:i<4?"danger":"warning",
  reason:i%3===0?"5xx 오류율이 규칙 임계값을 초과함":"복합 요청 특징의 이상 점수가 모델 임계값을 초과함",
}));
const representativeLogs=Array.from({length:30},(_,i)=>({
  event_id:`event-${i+1}`,occurred_at:new Date(Date.UTC(2026,11,1,10,0,i)).toISOString(),
  method:i%4===0?"POST":"GET",path:i%4===0?"/api/orders":"/api/inventory/2",
  status:i%4===0?503:200,duration_ms:i%4===0?1250+i*9:820+i*7,request_id:`request-${String(i+1).padStart(3,"0")}`,
}));
const report={
  id:"30000000-0000-0000-0000-000000000001",incident_id:incidentId,version:1,
  generated_at:"2026-12-01T10:30:00Z",snapshot:{schema_version:"incident-report/v1",version:1,
    generated_at:"2026-12-01T10:30:00Z",incident:{id:incidentId,title:"주문 API 오류율 및 지연 이상",
      type:"availability",severity:"danger",status:"investigating",opened_at:"2026-12-01T10:00:00Z",
      last_signal_at:"2026-12-01T10:23:00Z",closed_at:null,false_positive:false},signals,
    representative_logs:representativeLogs,notes:[
      {author:"operator",created_at:"2026-12-01T10:12:00Z",content:"주문 API와 재고 API의 상태를 확인하고 있으며 외부 의존성 응답 시간도 함께 점검 중입니다."},
      {author:"operator",created_at:"2026-12-01T10:18:00Z",content:"규칙 탐지와 AI 탐지가 공통으로 지연 증가 구간을 지목했습니다."},
    ],status_history:[
      {from_status:null,to_status:"open",changed_by:"system",changed_at:"2026-12-01T10:00:00Z"},
      {from_status:"open",to_status:"investigating",changed_by:"operator",changed_at:"2026-12-01T10:05:00Z"},
    ],generative_analysis:{validation_status:"valid",output:{
      observation_summary:"주문 요청의 5xx 비율과 재고 조회 지연이 같은 시간대에 증가했습니다.",
      cause_candidates:[{title:"주문 처리 외부 의존성의 응답 지연 가능성",confidence:"medium",evidence_ids:["signal-1","event-1"]}],
      uncertainty:"현재 근거만으로 단일 원인을 확정할 수 없습니다.",
      additional_checks:["주문 서비스 의존성별 지연을 확인합니다.","동일 시간대 배포 이력을 확인합니다."],
      manual_actions:["담당자가 주문 실패 샘플의 request ID를 추적합니다."],
    }}},
};

createServer((request,response)=>{
  if(request.url===`/api/v1/incidents/${incidentId}/reports/1`){
    response.writeHead(200,{"content-type":"application/json; charset=utf-8"});response.end(JSON.stringify(report));return;
  }
  response.writeHead(404,{"content-type":"application/json"});response.end('{"error":"not_found"}');
}).listen(18080,"127.0.0.1",()=>console.log("report fixture API listening on 18080"));
