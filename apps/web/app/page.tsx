import LiveMetrics, {Point} from "./live-metrics";

async function load(): Promise<Point[]> {
  const base = process.env.API_INTERNAL_URL ?? "http://localhost:8080";
  try { return await fetch(`${base}/api/v1/overview?minutes=1440`, {cache:"no-store"}).then(r => r.ok ? r.json() : []); }
  catch { return []; }
}

export default async function Overview() {
  const points = await load();
  return <main><LiveMetrics initial={points}/></main>;
}

