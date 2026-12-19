import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import zlib from 'node:zlib';
import { DatabaseSync } from 'node:sqlite';
import { getConfig } from './config.js';
import { AppError } from './errors.js';
import type { BookSummary, SearchParams, SearchResult } from './types.js';

type SqlParam = string | number | null;

interface BookRow {
  id: number;
  title: string;
  author: string;
  authors_json: string;
  narrator: string;
  narrators_json: string;
  genres: string;
  genre_list_json: string;
  primary_genre: string | null;
  primary_genre_slug: string | null;
  cycle: string | null;
  cycle_number: number | null;
  duration_sec: number | null;
  year: number | null;
  bitrate_kbps: number | null;
  size_bytes: number | null;
  cover_url: string | null;
  page_url: string;
  page_path: string;
  description: string | null;
  added_date: string | null;
}

const BOOK_SELECT_COLUMNS = `
  b.id, b.title, b.author, b.authors_json, b.narrator, b.narrators_json,
  b.genres, b.genre_list_json, b.primary_genre, b.primary_genre_slug,
  b.cycle, b.cycle_number, b.duration_sec, b.year, b.bitrate_kbps, b.size_bytes,
  b.cover_url, b.page_url, b.page_path, b.description, b.added_date
`;

let dbInstance: DatabaseSync | null = null;
let dbInstancePath = '';

/**
 * Returns a path to an uncompressed SQLite file. Locally the raw file is used
 * directly. On Vercel we ship only catalog.sqlite.gz (to keep the repo/function
 * small and under GitHub's 100 MB file limit); on cold start it is unpacked to
 * /tmp once per function instance.
 */
function resolveReadableDbPath(): string {
  const { dbPath } = getConfig();
  if (fs.existsSync(dbPath)) return dbPath;

  const gzPath = `${dbPath}.gz`;
  if (!fs.existsSync(gzPath)) {
    throw new AppError(503, 'CATALOG_NOT_READY', 'Catalog database has not been built yet');
  }

  const stat = fs.statSync(gzPath);
  const tmpPath = path.join(os.tmpdir(), `abooks-catalog-${stat.size}-${Math.floor(stat.mtimeMs)}.sqlite`);
  if (!fs.existsSync(tmpPath) || fs.statSync(tmpPath).size === 0) {
    try {
      const tmpFile = `${tmpPath}.${process.pid}.tmp`;
      fs.writeFileSync(tmpFile, zlib.gunzipSync(fs.readFileSync(gzPath)));
      fs.renameSync(tmpFile, tmpPath);
    } catch (error) {
      throw new AppError(
        503,
        'CATALOG_NOT_READY',
        `Could not unpack catalog database: ${error instanceof Error ? error.message : String(error)}`,
      );
    }
  }
  return tmpPath;
}

export function getDb(): DatabaseSync {
  const resolvedPath = resolveReadableDbPath();
  if (dbInstance && dbInstancePath === resolvedPath) return dbInstance;
  const db = new DatabaseSync(resolvedPath, { readOnly: true });
  db.exec('PRAGMA busy_timeout = 3000');
  dbInstance = db;
  dbInstancePath = resolvedPath;
  return db;
}

export function closeDbForTests(): void {
  if (dbInstance) {
    try {
      dbInstance.close();
    } catch {
      // ignore
    }
  }
  dbInstance = null;
  dbInstancePath = '';
}

function safeJsonArray(value: string): string[] {
  try {
    const parsed = JSON.parse(value);
    if (Array.isArray(parsed)) return parsed.filter((item): item is string => typeof item === 'string');
  } catch {
    // fall through
  }
  return [];
}

function mapBookRow(row: BookRow): BookSummary {
  const authors = safeJsonArray(row.authors_json);
  const narrators = safeJsonArray(row.narrators_json);
  const genreList = safeJsonArray(row.genre_list_json);
  return {
    id: Number(row.id),
    title: row.title,
    author: row.author || authors.join(', '),
    authors: authors.length > 0 ? authors : row.author ? [row.author] : [],
    narrator: row.narrator || narrators.join(', '),
    narrators: narrators.length > 0 ? narrators : row.narrator ? [row.narrator] : [],
    genres: row.genres || genreList.join(', '),
    genreList: genreList.length > 0 ? genreList : row.genres ? [row.genres] : [],
    primaryGenre: row.primary_genre,
    primaryGenreSlug: row.primary_genre_slug,
    cycle: row.cycle,
    cycleNumber: row.cycle_number !== null ? Number(row.cycle_number) : null,
    durationSec: row.duration_sec !== null ? Number(row.duration_sec) : null,
    year: row.year !== null ? Number(row.year) : null,
    bitrateKbps: row.bitrate_kbps !== null ? Number(row.bitrate_kbps) : null,
    sizeBytes: row.size_bytes !== null ? Number(row.size_bytes) : null,
    coverUrl: row.cover_url,
    pageUrl: row.page_url,
    pagePath: row.page_path,
    description: row.description,
    addedDate: row.added_date,
  };
}

function tokenizeQuery(query: string): string[] {
  return query
    .toLowerCase()
    .split(/[^\p{L}\p{N}]+/u)
    .map((token) => token.trim())
    .filter(Boolean);
}

function charLength(value: string): number {
  return Array.from(value).length;
}

function buildOrderBy(
  hasFts: boolean,
  sort: SearchParams['sort'],
): string {
  if (hasFts && (sort === undefined || sort === 'relevance')) {
    return 'bm25(books_fts, 10.0, 8.0, 4.0, 2.0, 1.0) ASC, b.id DESC';
  }
  switch (sort) {
    case 'oldest':
      return '(b.added_date IS NULL) ASC, b.added_date ASC, b.id ASC';
    case 'duration_asc':
      return '(b.duration_sec IS NULL) ASC, b.duration_sec ASC, b.id DESC';
    case 'duration_desc':
      return '(b.duration_sec IS NULL) ASC, b.duration_sec DESC, b.id DESC';
    case 'newest':
    case 'relevance':
    default:
      return '(b.added_date IS NULL) ASC, b.added_date DESC, b.id DESC';
  }
}

const COMPACT_SEARCH_SQL =
  "replace(replace(replace(replace(replace(replace(replace(replace(b.search_text, '-', ''), '–', ''), '—', ''), '.', ''), ' ', ''), '·', ''), '_', ''), '/', '')";

export function searchBooks(params: SearchParams): SearchResult {
  const db = getDb();
  const q = params.q.trim().slice(0, 200);
  const tokens = tokenizeQuery(q);
  const ftsTokens = tokens.filter((token) => charLength(token) >= 3);
  const shortTokens = tokens.filter((token) => charLength(token) < 3);
  // Queries like "S-T-I-K-S" / "С-Т-И-К-С" tokenize into single letters.
  // Matching those letters independently produces huge noise, so match the
  // compacted phrase against a compacted copy of the searchable text instead.
  const isCompactAcronym = tokens.length >= 2 && tokens.every((token) => charLength(token) === 1);

  if (q && tokens.length === 0) {
    return { total: 0, limit: params.limit, offset: params.offset, hasMore: false, items: [] };
  }

  const where: string[] = [];
  const sqlParams: SqlParam[] = [];
  let from = 'books b';
  let hasFts = false;

  if (isCompactAcronym) {
    where.push(`instr(${COMPACT_SEARCH_SQL}, ?) > 0`);
    sqlParams.push(tokens.join(''));
  } else if (tokens.length > 0 && ftsTokens.length > 0) {
    hasFts = true;
    from = 'books_fts JOIN books b ON b.id = books_fts.rowid';
    const matchExpr = ftsTokens.map((token) => `"${token.replace(/"/g, '""')}"`).join(' AND ');
    where.push('books_fts MATCH ?');
    sqlParams.push(matchExpr);
  } else if (tokens.length > 0) {
    // Only 1-2 character tokens: trigram FTS cannot help, use the precomputed lowercase text.
    for (const token of tokens) {
      where.push('instr(b.search_text, ?) > 0');
      sqlParams.push(token);
    }
  }

  if (!isCompactAcronym && tokens.length > 0 && ftsTokens.length > 0) {
    for (const token of shortTokens) {
      where.push('instr(b.search_text, ?) > 0');
      sqlParams.push(token);
    }
  }

  if (params.genre) {
    where.push('(b.primary_genre_slug = ? OR instr(b.genres_lc, ?) > 0)');
    sqlParams.push(params.genre, params.genre.toLowerCase());
  }

  const whereSql = where.length > 0 ? `WHERE ${where.join(' AND ')}` : '';
  const countRow = db
    .prepare(`SELECT COUNT(*) AS c FROM ${from} ${whereSql}`)
    .get(...sqlParams) as { c: number } | undefined;
  const total = Number(countRow?.c ?? 0);

  const orderBy = buildOrderBy(hasFts, params.sort);
  const rows = db
    .prepare(
      `SELECT ${BOOK_SELECT_COLUMNS} FROM ${from} ${whereSql} ORDER BY ${orderBy} LIMIT ? OFFSET ?`,
    )
    .all(...sqlParams, params.limit, params.offset) as unknown as BookRow[];

  return {
    total,
    limit: params.limit,
    offset: params.offset,
    hasMore: params.offset + rows.length < total,
    items: rows.map(mapBookRow),
  };
}

export function getBookById(id: number): BookSummary | null {
  const db = getDb();
  const row = db
    .prepare(`SELECT ${BOOK_SELECT_COLUMNS} FROM books b WHERE b.id = ?`)
    .get(id) as BookRow | undefined;
  return row ? mapBookRow(row) : null;
}

export interface GenreInfo {
  slug: string;
  title: string;
  count: number;
}

export function listGenres(): GenreInfo[] {
  const db = getDb();
  const rows = db
    .prepare(
      `SELECT primary_genre_slug AS slug, MIN(primary_genre) AS title, COUNT(*) AS count
       FROM books
       WHERE primary_genre_slug IS NOT NULL AND primary_genre_slug <> ''
       GROUP BY primary_genre_slug
       ORDER BY count DESC, title ASC`,
    )
    .all() as unknown as Array<{ slug: string; title: string | null; count: number }>;
  return rows.map((row) => ({
    slug: row.slug,
    title: row.title || row.slug,
    count: Number(row.count),
  }));
}

export interface CatalogMeta {
  books: number;
  totalPages: number | null;
  builtAt: string | null;
  crawledPages: number | null;
  failedPages: number | null;
  baseUrl: string | null;
}

export function getCatalogMeta(): CatalogMeta {
  const db = getDb();
  const countRow = db.prepare('SELECT COUNT(*) AS c FROM books').get() as { c: number } | undefined;
  const metaRows = db.prepare('SELECT key, value FROM meta').all() as unknown as Array<{ key: string; value: string }>;
  const meta = new Map(metaRows.map((row) => [row.key, row.value]));
  const num = (key: string): number | null => {
    const value = meta.get(key);
    if (value === undefined) return null;
    const parsed = Number(value);
    return Number.isFinite(parsed) ? parsed : null;
  };
  return {
    books: Number(countRow?.c ?? 0),
    totalPages: num('total_pages'),
    builtAt: meta.get('built_at') ?? null,
    crawledPages: num('crawled_pages'),
    failedPages: num('failed_pages'),
    baseUrl: meta.get('source_base_url') ?? null,
  };
}
