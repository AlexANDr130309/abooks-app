import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { DatabaseSync } from 'node:sqlite';
import { initCrawlerDb, createBookUpsert, buildFtsIndex, setMeta } from '../src/crawler/schema.js';
import { closeDbForTests, searchBooks } from '../src/db.js';
import type { CatalogBookInput } from '../src/types.js';

function book(partial: Partial<CatalogBookInput> & { id: number; title: string }): CatalogBookInput {
  return {
    author: '',
    authors: [],
    narrator: '',
    narrators: [],
    genres: '',
    genreList: [],
    primaryGenre: null,
    primaryGenreSlug: null,
    cycle: null,
    cycleNumber: null,
    durationSec: 3600,
    year: null,
    bitrateKbps: 128,
    sizeBytes: null,
    coverUrl: null,
    pageUrl: `https://baza-knig.top/x-${partial.id}.html`,
    pagePath: `/x-${partial.id}.html`,
    description: null,
    addedDate: '2026-01-01',
    ...partial,
  };
}

const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'abooks-acronym-test-'));
const dbPath = path.join(tmpDir, 'catalog.sqlite');

test.before(() => {
  const db = new DatabaseSync(dbPath);
  initCrawlerDb(db);
  const upsert = createBookUpsert(db);
  upsert(
    [
      book({ id: 1, title: 'S-T-I-K-S. Человеческий улей', author: 'Каменистый Артем', authors: ['Каменистый Артем'], cycle: 'S-T-I-K-S : Похождения Карата', cycleNumber: 1 }),
      book({ id: 2, title: 'Стикс', author: 'Андреева Наталья', authors: ['Андреева Наталья'] }),
      book({ id: 3, title: 'С-Т-И-К-С. Проверочная книга', author: 'Тестовый Автор', authors: ['Тестовый Автор'] }),
      book({ id: 4, title: 'Сказки народов мира', author: 'Сборник', authors: ['Сборник'], narrator: 'Иванов Иван', genres: 'Сказки' }),
      book({ id: 5, title: 'Обычная книга', author: 'Пушкин Александр', authors: ['Пушкин Александр'] }),
    ],
    new Date().toISOString(),
  );
  buildFtsIndex(db);
  setMeta(db, 'total_pages', '1');
  db.exec('PRAGMA wal_checkpoint(TRUNCATE)');
  db.exec('PRAGMA journal_mode = DELETE');
  db.close();
  process.env.CATALOG_DB_PATH = dbPath;
  closeDbForTests();
});

test.after(() => {
  closeDbForTests();
  delete process.env.CATALOG_DB_PATH;
  fs.rmSync(tmpDir, { recursive: true, force: true });
});

test('compact acronym query S-T-I-K-S matches the title and cycle, not unrelated books', () => {
  const res = searchBooks({ q: 'S-T-I-K-S', limit: 20, offset: 0 });
  assert.deepEqual(res.items.map((item) => item.id), [1]);
});

test('compact acronym query С-Т-И-К-С is matched literally, not as independent Cyrillic letters', () => {
  const res = searchBooks({ q: 'С-Т-И-К-С', limit: 20, offset: 0 });
  // Matches both the hyphenated spelling (3) and the compact word "Стикс" (2),
  // but not books that merely contain the individual letters с, т, и, к, с.
  assert.deepEqual(res.items.map((item) => item.id).sort(), [2, 3]);
});

test('spaced and lowercase acronyms are treated the same way', () => {
  const res = searchBooks({ q: 's t i k s', limit: 20, offset: 0 });
  assert.deepEqual(res.items.map((item) => item.id), [1]);
});

test('normal word searches still use FTS and short-token fallback', () => {
  const fts = searchBooks({ q: 'улей', limit: 20, offset: 0 });
  assert.deepEqual(fts.items.map((item) => item.id), [1]);

  const cyrillicWord = searchBooks({ q: 'Стикс', limit: 20, offset: 0 });
  assert.deepEqual(cyrillicWord.items.map((item) => item.id), [2]);

  const short = searchBooks({ q: 'Ив', limit: 20, offset: 0 });
  assert.deepEqual(short.items.map((item) => item.id), [4]);
});
