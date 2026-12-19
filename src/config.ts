import path from 'node:path';

function intEnv(name: string, fallback: number): number {
  const raw = process.env[name];
  if (!raw) return fallback;
  const value = Number(raw);
  return Number.isFinite(value) && value > 0 ? value : fallback;
}

export function getConfig() {
  return {
    baseUrl: (process.env.BAZA_BASE_URL || 'https://baza-knig.top').replace(/\/+$/, ''),
    dbPath: process.env.CATALOG_DB_PATH || path.join(process.cwd(), 'data', 'catalog.sqlite'),
    apiKey: process.env.API_KEY || '',
    manifestCacheTtlMs: intEnv('MANIFEST_CACHE_TTL_MS', 5 * 60 * 1000),
    upstreamTimeoutMs: intEnv('UPSTREAM_TIMEOUT_MS', 15_000),
  };
}
