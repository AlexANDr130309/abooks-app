import fs from 'node:fs';
import path from 'node:path';
import { parseArgs } from 'node:util';
import { DatabaseSync } from 'node:sqlite';
import { fetchBazaPage } from '../source/bazaClient.js';
import { parseListingPage } from '../source/bazaParser.js';
import { buildFtsIndex, createBookUpsert, initCrawlerDb, setMeta } from './schema.js';

interface CliOptions {
  db: string;
  baseUrl: string;
  from: number;
  to: number | null;
  concurrency: number;
  delayMs: number;
  maxPages: number | null;
  force: boolean;
  reset: boolean;
}

function parseCli(): CliOptions {
  const { values } = parseArgs({
    options: {
      db: { type: 'string', default: path.join(process.cwd(), 'data', 'catalog.sqlite') },
      'base-url': { type: 'string', default: process.env.BAZA_BASE_URL || 'https://baza-knig.top' },
      from: { type: 'string', default: '1' },
      to: { type: 'string' },
      concurrency: { type: 'string', default: '1' },
      delay: { type: 'string', default: '1200' },
      'max-pages': { type: 'string' },
      force: { type: 'boolean', default: false },
      reset: { type: 'boolean', default: false },
    },
    allowPositionals: false,
  });

  const positiveInt = (value: string | undefined, fallback: number, min = 1): number => {
    if (value === undefined) return fallback;
    const parsed = Number(value);
    return Number.isFinite(parsed) && parsed >= min ? Math.floor(parsed) : fallback;
  };

  return {
    db: path.resolve(values.db as string),
    baseUrl: String(values['base-url']).replace(/\/+$/, ''),
    from: positiveInt(values.from as string | undefined, 1),
    to: values.to !== undefined ? positiveInt(values.to as string, 1) : null,
    concurrency: positiveInt(values.concurrency as string | undefined, 1, 1),
    delayMs: positiveInt(values.delay as string | undefined, 1200, 0),
    maxPages: values['max-pages'] !== undefined ? positiveInt(values['max-pages'] as string, 1) : null,
    force: Boolean(values.force),
    reset: Boolean(values.reset),
  };
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function jitter(ms: number): number {
  if (ms <= 0) return 0;
  return Math.round(ms * (0.75 + Math.random() * 0.5));
}

function formatDuration(ms: number): string {
  const totalSec = Math.round(ms / 1000);
  const min = Math.floor(totalSec / 60);
  const sec = totalSec % 60;
  if (min === 0) return `${sec}s`;
  return `${min}m${String(sec).padStart(2, '0')}s`;
}

async function main(): Promise<void> {
  const opts = parseCli();
  fs.mkdirSync(path.dirname(opts.db), { recursive: true });

  if (opts.reset && fs.existsSync(opts.db)) {
    fs.rmSync(opts.db, { force: true });
    fs.rmSync(`${opts.db}-wal`, { force: true });
    fs.rmSync(`${opts.db}-shm`, { force: true });
  }

  const db = new DatabaseSync(opts.db);
  initCrawlerDb(db);
  const upsertBooks = createBookUpsert(db);

  const markState = db.prepare(`
    INSERT INTO crawl_state(page, ok, items, fetched_at, error)
    VALUES (?, ?, ?, ?, ?)
    ON CONFLICT(page) DO UPDATE SET
      ok = excluded.ok,
      items = excluded.items,
      fetched_at = excluded.fetched_at,
      error = excluded.error
  `);

  const recordSuccess = (page: number, items: number): void => {
    markState.run(page, 1, items, new Date().toISOString(), null);
  };
  const recordFailure = (page: number, error: unknown): void => {
    const message = error instanceof Error ? error.message : String(error);
    markState.run(page, 0, 0, new Date().toISOString(), message.slice(0, 500));
  };

  console.log(`[crawl] db=${opts.db} base=${opts.baseUrl} concurrency=${opts.concurrency} delay=${opts.delayMs}ms`);

  // Page 1 also tells us the total number of listing pages.
  const startedAt = Date.now();
  const firstHtml = await fetchBazaPage('/', { timeoutMs: 30_000, retries: 3 });
  const firstPage = parseListingPage(firstHtml, opts.baseUrl);
  if (!firstPage.totalPages) {
    throw new Error('Could not determine total pages from the first listing page');
  }
  const totalPages = firstPage.totalPages;
  setMeta(db, 'total_pages', String(totalPages));
  setMeta(db, 'source_base_url', opts.baseUrl);
  setMeta(db, 'schema_version', '1');

  const lastPage = Math.min(totalPages, opts.to ?? totalPages);
  const startPage = Math.max(1, opts.from);
  const cappedLastPage = opts.maxPages !== null ? Math.min(lastPage, startPage + opts.maxPages - 1) : lastPage;

  console.log(`[crawl] discovered ${totalPages} pages; planned range ${startPage}..${cappedLastPage}`);

  let processed = 0;
  let failed = 0;

  const handlePage = (page: number, html: string): number => {
    const parsed = parseListingPage(html, opts.baseUrl);
    const now = new Date().toISOString();
    upsertBooks(parsed.items, now);
    recordSuccess(page, parsed.items.length);
    processed++;
    return parsed.items.length;
  };

  // Save page 1 when it is part of the requested range.
  if (startPage <= 1 && 1 <= cappedLastPage) {
    const count = handlePage(1, firstHtml);
    console.log(`[crawl] page 1/${cappedLastPage}: ${count} items`);
  }

  const donePages = new Set<number>();
  if (!opts.force) {
    const rows = db.prepare('SELECT page FROM crawl_state WHERE ok = 1').all() as Array<{ page: number }>;
    for (const row of rows) donePages.add(Number(row.page));
  }

  const queue: number[] = [];
  for (let page = startPage; page <= cappedLastPage; page++) {
    if (page === 1 && startPage <= 1 && cappedLastPage >= 1) continue;
    if (donePages.has(page)) continue;
    queue.push(page);
  }
  console.log(`[crawl] queue: ${queue.length} pages to fetch (skipped ${donePages.size} already done)`);

  let nextIndex = 0;
  let cooldownUntil = 0;
  let consecutiveFailures = 0;
  let abortReason: string | null = null;
  const MAX_CONSECUTIVE_FAILURES = 6;
  const waitOutCooldown = async (): Promise<void> => {
    while (!abortReason && Date.now() < cooldownUntil) {
      await sleep(Math.min(5000, cooldownUntil - Date.now()));
    }
  };
  const noteFailure = (page: number, error: unknown): void => {
    failed++;
    consecutiveFailures++;
    recordFailure(page, error);
    const message = error instanceof Error ? error.message : String(error);
    console.warn(`[crawl] page ${page} failed: ${message}`);
    if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
      if (!abortReason) {
        abortReason = `stopped after ${consecutiveFailures} consecutive upstream failures`;
        console.error(`[crawl] ${abortReason}. Progress is saved; re-run the same command later to resume.`);
      }
      return;
    }
    // A burst of network failures usually means the site temporarily throttled us.
    // Pause all workers with exponential backoff instead of hammering the upstream.
    if (consecutiveFailures >= 3) {
      const pauseMs = Math.min(60_000, 15_000 * 2 ** (consecutiveFailures - 3));
      cooldownUntil = Math.max(cooldownUntil, Date.now() + pauseMs);
      console.warn(`[crawl] ${consecutiveFailures} consecutive failures; cooling down for ${Math.round(pauseMs / 1000)}s`);
    }
  };
  const fetchPageWithRetries = async (page: number): Promise<string> => {
    // One attempt per page; failed pages are retried in a separate pass after the queue.
    return fetchBazaPage(`/page/${page}/`, { timeoutMs: 12_000, retries: 0 });
  };

  const worker = async (): Promise<void> => {
    for (;;) {
      if (abortReason) return;
      await waitOutCooldown();
      if (abortReason) return;
      const index = nextIndex++;
      if (index >= queue.length) return;
      const page = queue[index];
      await sleep(jitter(opts.delayMs));
      if (abortReason) return;
      try {
        const html = await fetchPageWithRetries(page);
        const count = handlePage(page, html);
        consecutiveFailures = 0;
        if (processed % 50 === 0 || processed <= 10) {
          const elapsed = formatDuration(Date.now() - startedAt);
          console.log(`[crawl] processed=${processed} failed=${failed} lastPage=${page} items=${count} elapsed=${elapsed}`);
        }
      } catch (error) {
        noteFailure(page, error);
      }
    }
  };

  await Promise.all(Array.from({ length: Math.min(opts.concurrency, Math.max(1, queue.length)) }, () => worker()));

  if (abortReason) {
    console.error(`[crawl] aborted: ${abortReason}. Re-run the same command later to continue from saved progress.`);
    db.exec('PRAGMA wal_checkpoint(TRUNCATE)');
    db.close();
    process.exitCode = 1;
    return;
  }

  // Retry failed pages once more, sequentially and with a longer delay.
  const failedRows = db
    .prepare('SELECT page FROM crawl_state WHERE ok = 0 AND page BETWEEN ? AND ? ORDER BY page')
    .all(startPage, cappedLastPage) as Array<{ page: number }>;
  const failedPages = failedRows.map((row) => Number(row.page));
  if (failedPages.length > 0) {
    console.log(`[crawl] retrying ${failedPages.length} failed pages: ${failedPages.slice(0, 20).join(', ')}${failedPages.length > 20 ? '…' : ''}`);
    const remainingFailures: number[] = [];
    for (const page of failedPages) {
      if (abortReason) break;
      await waitOutCooldown();
      if (abortReason) break;
      await sleep(1000 + Math.floor(Math.random() * 500));
      try {
        const html = await fetchPageWithRetries(page);
        handlePage(page, html);
      } catch (error) {
        remainingFailures.push(page);
        noteFailure(page, error);
      }
    }
    console.log(`[crawl] retry pass done; still failed: ${remainingFailures.length}`);
  }

  if (abortReason) {
    console.error(`[crawl] aborted while retrying: ${abortReason}. Re-run the same command later to continue.`);
    db.exec('PRAGMA wal_checkpoint(TRUNCATE)');
    db.close();
    process.exitCode = 1;
    return;
  }

  const finalFailures = db
    .prepare('SELECT page, error FROM crawl_state WHERE ok = 0 AND page BETWEEN ? AND ? ORDER BY page')
    .all(startPage, cappedLastPage) as Array<{ page: number; error: string | null }>;
  if (finalFailures.length > 0) {
    console.warn(`[crawl] pages still failed (${finalFailures.length}): ${finalFailures.map((row) => row.page).slice(0, 30).join(', ')}`);
  }

  console.log('[crawl] rebuilding FTS index…');
  buildFtsIndex(db);
  const countRow = db.prepare('SELECT COUNT(*) AS c FROM books').get() as { c: number };
  setMeta(db, 'built_at', new Date().toISOString());
  setMeta(db, 'crawled_pages', String(cappedLastPage));
  setMeta(db, 'failed_pages', String(finalFailures.length));
  db.exec('PRAGMA optimize');
  db.exec('PRAGMA wal_checkpoint(TRUNCATE)');
  db.exec('PRAGMA journal_mode = DELETE');

  const stat = fs.statSync(opts.db);
  console.log(
    `[crawl] finished in ${formatDuration(Date.now() - startedAt)}: books=${countRow.c} failedPages=${finalFailures.length} db=${opts.db} size=${(stat.size / 1024 / 1024).toFixed(1)}MB`,
  );

  db.close();
}

main().catch((error) => {
  console.error('[crawl] fatal:', error);
  process.exitCode = 1;
});
