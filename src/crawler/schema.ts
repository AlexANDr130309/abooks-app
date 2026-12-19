import type { DatabaseSync } from 'node:sqlite';
import type { CatalogBookInput } from '../types.js';
import { lowerSearchText } from '../utils/text.js';

export const SCHEMA_VERSION = 1;

export const SCHEMA_SQL = `
CREATE TABLE IF NOT EXISTS meta (
  key TEXT PRIMARY KEY,
  value TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS crawl_state (
  page INTEGER PRIMARY KEY,
  ok INTEGER NOT NULL DEFAULT 0,
  items INTEGER NOT NULL DEFAULT 0,
  fetched_at TEXT NOT NULL,
  error TEXT
);

CREATE TABLE IF NOT EXISTS books (
  id INTEGER PRIMARY KEY,
  title TEXT NOT NULL,
  author TEXT NOT NULL DEFAULT '',
  authors_json TEXT NOT NULL DEFAULT '[]',
  narrator TEXT NOT NULL DEFAULT '',
  narrators_json TEXT NOT NULL DEFAULT '[]',
  genres TEXT NOT NULL DEFAULT '',
  genre_list_json TEXT NOT NULL DEFAULT '[]',
  primary_genre TEXT,
  primary_genre_slug TEXT,
  cycle TEXT,
  cycle_number INTEGER,
  duration_sec INTEGER,
  year INTEGER,
  bitrate_kbps INTEGER,
  size_bytes INTEGER,
  cover_url TEXT,
  page_url TEXT NOT NULL,
  page_path TEXT NOT NULL,
  description TEXT,
  added_date TEXT,
  crawled_at TEXT NOT NULL,
  search_text TEXT NOT NULL DEFAULT '',
  genres_lc TEXT NOT NULL DEFAULT ''
);

CREATE INDEX IF NOT EXISTS idx_books_added ON books(added_date DESC, id DESC);
CREATE INDEX IF NOT EXISTS idx_books_primary_genre ON books(primary_genre_slug);
CREATE INDEX IF NOT EXISTS idx_books_duration ON books(duration_sec);

CREATE VIRTUAL TABLE IF NOT EXISTS books_fts USING fts5(
  title,
  author,
  narrator,
  cycle,
  genres,
  content='books',
  content_rowid='id',
  tokenize='trigram'
);
`;

const UPSERT_SQL = `
INSERT INTO books (
  id, title, author, authors_json, narrator, narrators_json,
  genres, genre_list_json, primary_genre, primary_genre_slug,
  cycle, cycle_number, duration_sec, year, bitrate_kbps, size_bytes,
  cover_url, page_url, page_path, description, added_date, crawled_at,
  search_text, genres_lc
) VALUES (
  ?, ?, ?, ?, ?, ?,
  ?, ?, ?, ?,
  ?, ?, ?, ?, ?, ?,
  ?, ?, ?, ?, ?, ?,
  ?, ?
)
ON CONFLICT(id) DO UPDATE SET
  title = excluded.title,
  author = excluded.author,
  authors_json = excluded.authors_json,
  narrator = excluded.narrator,
  narrators_json = excluded.narrators_json,
  genres = excluded.genres,
  genre_list_json = excluded.genre_list_json,
  primary_genre = excluded.primary_genre,
  primary_genre_slug = excluded.primary_genre_slug,
  cycle = excluded.cycle,
  cycle_number = excluded.cycle_number,
  duration_sec = excluded.duration_sec,
  year = excluded.year,
  bitrate_kbps = excluded.bitrate_kbps,
  size_bytes = excluded.size_bytes,
  cover_url = excluded.cover_url,
  page_url = excluded.page_url,
  page_path = excluded.page_path,
  description = excluded.description,
  added_date = excluded.added_date,
  crawled_at = excluded.crawled_at,
  search_text = excluded.search_text,
  genres_lc = excluded.genres_lc
`;

export function initCrawlerDb(db: DatabaseSync): void {
  db.exec('PRAGMA journal_mode = WAL');
  db.exec('PRAGMA synchronous = NORMAL');
  db.exec('PRAGMA temp_store = MEMORY');
  db.exec('PRAGMA busy_timeout = 5000');
  db.exec(SCHEMA_SQL);
  setMeta(db, 'schema_version', String(SCHEMA_VERSION));
}

export function setMeta(db: DatabaseSync, key: string, value: string): void {
  db.prepare('INSERT INTO meta(key, value) VALUES(?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value').run(
    key,
    value,
  );
}

export function getMeta(db: DatabaseSync, key: string): string | null {
  const row = db.prepare('SELECT value FROM meta WHERE key = ?').get(key) as { value?: string } | undefined;
  return typeof row?.value === 'string' ? row.value : null;
}

export interface UpsertBooks {
  (items: CatalogBookInput[], crawledAt: string): void;
}

export function createBookUpsert(db: DatabaseSync): UpsertBooks {
  const stmt = db.prepare(UPSERT_SQL);
  return (items, crawledAt) => {
    if (items.length === 0) return;
    db.exec('BEGIN IMMEDIATE');
    try {
      for (const item of items) {
        const searchText = lowerSearchText([
          item.title,
          item.author,
          item.narrator,
          item.genres,
          item.primaryGenre,
          item.cycle,
          item.cycleNumber !== null ? String(item.cycleNumber) : null,
        ]);
        stmt.run(
          item.id,
          item.title,
          item.author,
          JSON.stringify(item.authors),
          item.narrator,
          JSON.stringify(item.narrators),
          item.genres,
          JSON.stringify(item.genreList),
          item.primaryGenre,
          item.primaryGenreSlug,
          item.cycle,
          item.cycleNumber,
          item.durationSec,
          item.year,
          item.bitrateKbps,
          item.sizeBytes,
          item.coverUrl,
          item.pageUrl,
          item.pagePath,
          item.description,
          item.addedDate,
          crawledAt,
          searchText,
          item.genres.toLowerCase(),
        );
      }
      db.exec('COMMIT');
    } catch (error) {
      db.exec('ROLLBACK');
      throw error;
    }
  };
}

export function buildFtsIndex(db: DatabaseSync): void {
  db.exec("INSERT INTO books_fts(books_fts) VALUES('rebuild')");
}
