import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { DatabaseSync } from 'node:sqlite';
import { app } from '../src/http-app.js';
import { buildFtsIndex, createBookUpsert, initCrawlerDb, setMeta } from '../src/crawler/schema.js';
import { closeDbForTests } from '../src/db.js';
import { parseBookPage, parseListingPage } from '../src/source/bazaParser.js';
import { clearManifestCache } from '../src/source/manifestResolver.js';
import vercelEntry from '../src/index.js';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const listingHtml = fs.readFileSync(path.join(__dirname, 'fixtures', 'listing-page-1.html'), 'utf8');
const bookHtml = fs.readFileSync(path.join(__dirname, 'fixtures', 'book-185843.html'), 'utf8');

const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'abooks-api-test-'));
const dbPath = path.join(tmpDir, 'catalog.sqlite');
process.env.CATALOG_DB_PATH = dbPath;
process.env.BAZA_BASE_URL = 'https://baza-knig.top';
delete process.env.API_KEY;

function buildFixtureDb(): void {
  const db = new DatabaseSync(dbPath);
  initCrawlerDb(db);
  const upsert = createBookUpsert(db);
  const now = new Date().toISOString();

  const listing = parseListingPage(listingHtml);
  upsert(listing.items, now);

  const parsedBook = parseBookPage(bookHtml);
  const meta = parsedBook.metadata;
  const bookPath = '/detektivy-trillery/185843-klub-iskatelej-mertvecov-felisiti-shilds.html';
  upsert(
    [
      {
        id: 185843,
        title: 'Клуб искателей мертвецов',
        author: meta.author,
        authors: meta.authors,
        narrator: meta.narrator,
        narrators: meta.narrators,
        genres: meta.genres,
        genreList: meta.genreList,
        primaryGenre: meta.primaryGenre,
        primaryGenreSlug: meta.primaryGenreSlug,
        cycle: meta.cycle,
        cycleNumber: meta.cycleNumber,
        durationSec: meta.durationSec,
        year: meta.year,
        bitrateKbps: meta.bitrateKbps,
        sizeBytes: meta.sizeBytes,
        coverUrl: meta.coverUrl,
        pageUrl: `https://baza-knig.top${bookPath}`,
        pagePath: bookPath,
        description: meta.description,
        addedDate: meta.addedDate,
      },
    ],
    now,
  );

  buildFtsIndex(db);
  setMeta(db, 'total_pages', String(listing.totalPages));
  setMeta(db, 'built_at', now);
  setMeta(db, 'crawled_pages', '1');
  setMeta(db, 'failed_pages', '0');
  db.close();
}

buildFixtureDb();

test.after(() => {
  closeDbForTests();
  fs.rmSync(tmpDir, { recursive: true, force: true });
});

async function getJson(route: string, init?: RequestInit): Promise<{ status: number; body: any }> {
  const response = await app.request(`http://localhost${route}`, init);
  return { status: response.status, body: await response.json() };
}

test('GET /api/health reports catalog stats', async () => {
  const { status, body } = await getJson('/api/health');
  assert.equal(status, 200);
  assert.equal(body.ok, true);
  assert.equal(body.catalog.books, 12);
  assert.equal(body.catalog.totalPages, 9801);
});

test('search finds books by author, narrator, title and genre', async () => {
  const byAuthor = await getJson(`/api/search?q=${encodeURIComponent('Омер')}`);
  assert.equal(byAuthor.status, 200);
  assert.equal(byAuthor.body.total, 1);
  assert.equal(byAuthor.body.items[0].id, 185934);

  const byNarrator = await getJson(`/api/search?q=${encodeURIComponent('Греб')}`);
  assert.equal(byNarrator.body.total, 1);
  assert.equal(byNarrator.body.items[0].id, 185934);

  const byTitleAndAuthor = await getJson(`/api/search?q=${encodeURIComponent('Расследования Омер')}`);
  assert.equal(byTitleAndAuthor.body.total, 1);
  assert.equal(byTitleAndAuthor.body.items[0].id, 185934);

  const byGenre = await getJson(`/api/search?q=${encodeURIComponent('детективы')}&limit=50`);
  assert.ok(byGenre.body.total >= 1);
  assert.ok(byGenre.body.items.every((item: any) => item.genres.includes('Детективы')));

  const byCycle = await getJson(`/api/search?q=${encodeURIComponent('Сыщица')}`);
  assert.equal(byCycle.body.total, 1);
  assert.equal(byCycle.body.items[0].id, 185933);
});

test('search supports short 1-2 character queries via lowercase text', async () => {
  const { status, body } = await getJson(`/api/search?q=${encodeURIComponent('Ом')}`);
  assert.equal(status, 200);
  assert.ok(body.items.some((item: any) => item.id === 185934));

  const punctuationOnly = await getJson(`/api/search?q=${encodeURIComponent('!!!')}`);
  assert.equal(punctuationOnly.status, 200);
  assert.equal(punctuationOnly.body.total, 0);
  assert.deepEqual(punctuationOnly.body.items, []);
});

test('search supports genre filter, sorting and pagination', async () => {
  const all = await getJson('/api/search?limit=50');
  assert.equal(all.body.total, 12);
  assert.equal(all.body.items.length, 12);

  const filtered = await getJson('/api/search?genre=detektivy-trillery&limit=50');
  assert.equal(filtered.status, 200);
  assert.equal(filtered.body.total, 3);
  assert.ok(filtered.body.items.every((item: any) => item.primaryGenreSlug === 'detektivy-trillery'));

  const sorted = await getJson('/api/search?sort=duration_desc&limit=50');
  const durations = sorted.body.items
    .map((item: any) => item.durationSec)
    .filter((value: unknown): value is number => typeof value === 'number');
  assert.deepEqual(durations, [...durations].sort((a, b) => b - a));

  const page = await getJson('/api/search?limit=5&offset=5');
  assert.equal(page.body.total, 12);
  assert.equal(page.body.items.length, 5);
  assert.equal(page.body.hasMore, true);

  const page2 = await getJson('/api/search?limit=5&page=3');
  assert.equal(page2.body.offset, 10);
  assert.equal(page2.body.items.length, 2);
  assert.equal(page2.body.hasMore, false);
});

test('book endpoints return books and errors', async () => {
  const found = await getJson('/api/books/185934');
  assert.equal(found.status, 200);
  assert.equal(found.body.id, 185934);
  assert.equal(found.body.title, 'Расследования Зои Бентли');
  assert.deepEqual(found.body.authors, ['Омер Майк']);

  const missing = await getJson('/api/books/999999999');
  assert.equal(missing.status, 404);
  assert.equal(missing.body.error.code, 'BOOK_NOT_FOUND');

  const invalid = await getJson('/api/books/not-a-number');
  assert.equal(invalid.status, 400);
  assert.equal(invalid.body.error.code, 'INVALID_ID');

  const route404 = await getJson('/api/does-not-exist');
  assert.equal(route404.status, 404);
  assert.equal(route404.body.error.code, 'NOT_FOUND');
});

test('genres endpoint returns grouped genres', async () => {
  const { status, body } = await getJson('/api/genres');
  assert.equal(status, 200);
  const detective = body.items.find((genre: any) => genre.slug === 'detektivy-trillery');
  assert.ok(detective);
  assert.equal(detective.count, 3);
});

test('manifest resolves the live page format and caches it', async () => {
  const originalFetch = globalThis.fetch;
  const requested: string[] = [];
  globalThis.fetch = (async (input: string | URL | Request) => {
    requested.push(typeof input === 'string' ? input : input instanceof URL ? input.href : input.url);
    return new Response(bookHtml, { status: 200, headers: { 'content-type': 'text/html; charset=utf-8' } });
  }) as typeof fetch;

  try {
    clearManifestCache();

    const first = await getJson('/api/books/185843/manifest');
    assert.equal(first.status, 200);
    assert.equal(first.body.book.id, 185843);
    assert.equal(first.body.book.title, 'Клуб искателей мертвецов');
    assert.equal(first.body.book.year, 2026);
    assert.equal(first.body.cached, false);
    assert.equal(first.body.voices.length, 1);
    assert.equal(first.body.voices[0].voiceId, 1);
    assert.equal(first.body.voices[0].narrator, 'Федоров Кирилл');
    assert.equal(first.body.voices[0].trackCount, 32);
    assert.equal(first.body.voices[0].tracks.length, 32);
    assert.equal(first.body.expiresAt, 1797761777);
    assert.match(requested[0], /^https:\/\/baza-knig\.top\/detektivy-trillery\/185843-/);

    const second = await getJson('/api/books/185843/manifest');
    assert.equal(second.status, 200);
    assert.equal(second.body.cached, true);
    assert.equal(requested.length, 1, 'second request must be served from cache');

    const selectedVoice = await getJson('/api/books/185843/manifest?voice=1');
    assert.equal(selectedVoice.status, 200);
    assert.equal(selectedVoice.body.voices.length, 1);

    const missingVoice = await getJson('/api/books/185843/manifest?voice=99');
    assert.equal(missingVoice.status, 404);
    assert.equal(missingVoice.body.error.code, 'VOICE_NOT_FOUND');

    const invalidVoice = await getJson('/api/books/185843/manifest?voice=abc');
    assert.equal(invalidVoice.status, 400);
    assert.equal(invalidVoice.body.error.code, 'INVALID_REQUEST');

    const missingBook = await getJson('/api/books/999999999/manifest');
    assert.equal(missingBook.status, 404);
    assert.equal(missingBook.body.error.code, 'BOOK_NOT_FOUND');
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test('Vercel Hono entry exports a working default app', async () => {
  const health = await vercelEntry.request('http://localhost/api/health');
  assert.equal(health.status, 200);
  const healthBody = (await health.json()) as { ok: boolean };
  assert.equal(healthBody.ok, true);

  const search = await vercelEntry.request(`http://localhost/api/search?q=${encodeURIComponent('Омер')}`);
  assert.equal(search.status, 200);
  const searchBody = (await search.json()) as { total: number };
  assert.equal(searchBody.total, 1);
});

test('optional API_KEY protects endpoints except health', async () => {
  process.env.API_KEY = 'test-secret';
  try {
    const denied = await getJson('/api/search?q=test');
    assert.equal(denied.status, 401);
    assert.equal(denied.body.error.code, 'UNAUTHORIZED');

    const allowedHeader = await getJson('/api/search?q=%D0%9E%D0%BC%D0%B5%D1%80', {
      headers: { 'X-Api-Key': 'test-secret' },
    });
    assert.equal(allowedHeader.status, 200);

    const allowedBearer = await getJson('/api/search?q=%D0%9E%D0%BC%D0%B5%D1%80', {
      headers: { Authorization: 'Bearer test-secret' },
    });
    assert.equal(allowedBearer.status, 200);

    const health = await getJson('/api/health');
    assert.equal(health.status, 200);
  } finally {
    delete process.env.API_KEY;
  }
});
