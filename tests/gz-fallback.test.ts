import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import zlib from 'node:zlib';
import { fileURLToPath } from 'node:url';
import { DatabaseSync } from 'node:sqlite';
import { buildFtsIndex, createBookUpsert, initCrawlerDb, setMeta } from '../src/crawler/schema.js';
import { closeDbForTests, getCatalogMeta, searchBooks } from '../src/db.js';
import { parseListingPage } from '../src/source/bazaParser.js';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const listingHtml = fs.readFileSync(path.join(__dirname, 'fixtures', 'listing-page-1.html'), 'utf8');

test('unpacks catalog.sqlite.gz when the raw database is absent', () => {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'abooks-gz-test-'));
  const rawPath = path.join(tmpDir, 'catalog.sqlite');
  const db = new DatabaseSync(rawPath);
  initCrawlerDb(db);
  const items = parseListingPage(listingHtml).items.slice(0, 2);
  createBookUpsert(db)(items, new Date().toISOString());
  buildFtsIndex(db);
  setMeta(db, 'total_pages', '9801');
  db.exec('PRAGMA wal_checkpoint(TRUNCATE)');
  db.exec('PRAGMA journal_mode = DELETE');
  db.close();

  fs.writeFileSync(`${rawPath}.gz`, zlib.gzipSync(fs.readFileSync(rawPath)));
  fs.rmSync(rawPath);

  process.env.CATALOG_DB_PATH = rawPath;
  closeDbForTests();
  try {
    const meta = getCatalogMeta();
    assert.equal(meta.books, 2);
    assert.equal(meta.totalPages, 9801);

    const result = searchBooks({ q: 'Омер', limit: 20, offset: 0 });
    assert.equal(result.total, 1);
    assert.equal(result.items[0].id, 185934);
  } finally {
    closeDbForTests();
    delete process.env.CATALOG_DB_PATH;
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
});
