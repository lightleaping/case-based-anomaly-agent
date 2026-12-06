"use client";

import {useEffect, useMemo, useState} from "react";
import Link from "next/link";

export type Point = {bucket_start:string;requests:number;errors5xx:number;p95_duration_ms:number};

export default function LiveMetrics({initial}:{initial:Point[]}) {
  const [points,setPoints] = useState(initial);
  const [connected,setConnected] = useState(false);

  useEffect(()=>{
    const base = process.env.NEXT_PUBLIC_API_URL ?? "http://localhost:8080";
    const stream = new EventSource(`${base}/api/v1/events`);
    const onMetric = (event:MessageEvent<string>) => {
      const next = JSON.parse(event.data) as Point;
      setPoints(current => [...current.filter(p=>p.bucket_start!==next.bucket_start),next]
        .sort((a,b)=>a.bucket_start.localeCompare(b.bucket_start)).slice(-1440));
    };
    stream.addEventListener("connected",()=>setConnected(true));
    stream.addEventListener("metric",onMetric as EventListener);
    stream.onerror=()=>setConnected(false);
    return ()=>stream.close();
  },[]);

  const view = useMemo(()=>{
    const cutoff=Date.now()-60*60*1000;
    const recent=points.filter(p=>new Date(p.bucket_start).getTime()>=cutoff);
    const display=recent.length?recent:points.slice(-60);
    const requests=display.reduce((n,p)=>n+p.requests,0);
    const errors=display.reduce((n,p)=>n+p.errors5xx,0);
    return {display,requests,errors,latest:display.at(-1),isHistorical:recent.length===0&&points.length>0};
  },[points]);

  return <>
    <header><div><span className="eyebrow">LOGGUARD</span><h1>운영 현황</h1><nav className="header-links"><Link href="/incidents">사건 목록</Link><a href="http://localhost:8081/">테스트 쇼핑몰</a></nav></div><span className={connected ? "status ok" : "status stale"}>{connected ? "● 실시간 연결" : "○ 연결 대기"}</span></header>
    {view.isHistorical&&<p className="data-notice">최근 1시간에 새 로그가 없습니다. 아래에는 마지막으로 수집된 데이터가 표시됩니다. <strong>마지막 수집: {view.latest?new Date(view.latest.bucket_start).toLocaleString("ko-KR",{timeZone:"Asia/Seoul"}):"확인 불가"}</strong></p>}
    <section className="cards">
      <article><small>{view.isHistorical?"마지막 수집 구간 요청":"최근 1시간 요청"}</small><strong>{view.requests.toLocaleString()}</strong></article>
      <article><small>5xx 오류율</small><strong>{view.requests ? (view.errors/view.requests*100).toFixed(2) : "0.00"}%</strong></article>
      <article><small>{view.isHistorical?"마지막 p95 지연":"최근 p95 지연"}</small><strong>{view.latest ? view.latest.p95_duration_ms.toFixed(0) : "—"} ms</strong></article>
    </section>
    <section className="panel metric-panel"><h2>{view.isHistorical?"마지막 수집 구간의 분 단위 요청량":"분 단위 요청량"}</h2><p className="chart-description">각 막대는 1분 동안 수집된 HTTP 요청 수입니다. 막대가 높을수록 요청이 많으며, 마우스를 올리면 오류와 응답시간도 확인할 수 있습니다.</p>{view.display.length ? <div className="bars" aria-label="분 단위 HTTP 요청 수 막대그래프">{view.display.map(p=>{const errorRate=p.requests?p.errors5xx/p.requests*100:0;const occurredAt=new Date(p.bucket_start).toLocaleString("ko-KR",{timeZone:"Asia/Seoul"});return <div className="metric-bar" key={p.bucket_start} tabIndex={0} aria-label={`${occurredAt}, 요청 ${p.requests}건, 5xx 오류 ${p.errors5xx}건, p95 ${p.p95_duration_ms.toFixed(0)}밀리초`} style={{height:`${Math.max(4,Math.min(100,p.requests))}%`}}><span className="metric-tooltip"><strong>{occurredAt}</strong><span>요청 {p.requests.toLocaleString()}건</span><span>5xx 오류 {p.errors5xx.toLocaleString()}건 ({errorRate.toFixed(2)}%)</span><span>p95 응답 {p.p95_duration_ms.toFixed(0)} ms</span></span></div>})}</div> : <p>아직 수집된 로그가 없습니다. 쇼핑몰에서 요청을 발생시키면 여기에 표시됩니다.</p>}</section>
  </>;
}

