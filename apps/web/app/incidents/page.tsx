import Link from "next/link";

type Incident = {id:string;title:string;type:string;severity:string;status:string;opened_at:string;last_signal_at:string;signal_count:number;false_positive:boolean};

async function load():Promise<Incident[]> {
  const base=process.env.API_INTERNAL_URL??"http://localhost:8080";
  try{return await fetch(`${base}/api/v1/incidents`,{cache:"no-store"}).then(r=>r.ok?r.json():[])}catch{return []}
}

export default async function Incidents(){
  const incidents=await load();
  return <main><header><div><span className="eyebrow">LOGGUARD</span><h1>사건</h1><nav className="header-links"><Link href="/">운영 현황</Link><a href="http://localhost:8081/">테스트 쇼핑몰</a></nav></div></header>
    <section className="panel"><table><thead><tr><th>심각도</th><th>사건</th><th>상태</th><th>신호</th><th>최근 감지</th></tr></thead>
      <tbody>{incidents.map(item=><tr key={item.id}><td><span className={`badge ${item.severity}`}>{item.severity}</span></td><td><Link href={`/incidents/${item.id}`}>{item.title}</Link><small>{item.type}{item.false_positive?" · 오탐":""}</small></td><td>{item.status}</td><td>{item.signal_count}</td><td>{new Date(item.last_signal_at).toLocaleString("ko-KR",{timeZone:"Asia/Seoul"})}</td></tr>)}</tbody></table>
      {!incidents.length&&<p>아직 생성된 사건이 없습니다.</p>}</section></main>
}
