import { Hono } from 'hono';
import { cors } from 'hono/cors';
import type { ContentfulStatusCode } from 'hono/utils/http-status';
import { getConfig } from './config.js';
import { getBookById, getCatalogMeta, listGenres, searchBooks } from './db.js';
import { AppError } from './errors.js';
import { resolveManifest } from './source/manifestResolver.js';
import type { SearchParams } from './types.js';

export const app = new Hono();

app.use(
  '*',
  cors({
    origin: '*',
    allowMethods: ['GET', 'OPTIONS'],
    allowHeaders: ['Content-Type', 'Authorization', 'X-Api-Key'],
  }),
);

// Optional bearer / X-Api-Key protection. Disabled when API_KEY is empty.
app.use('/api/*', async (c, next) => {
  const apiKey = getConfig().apiKey;
  if (!apiKey || c.req.method === 'OPTIONS' || c.req.path === '/api/health') {
    await next();
    return;
  }
  const headerKey = c.req.header('x-api-key') || '';
  const auth = c.req.header('authorization') || '';
  const bearer = auth.toLowerCase().startsWith('bearer ') ? auth.slice(7).trim() : '';
  if (headerKey !== apiKey && bearer !== apiKey) {
    throw new AppError(401, 'UNAUTHORIZED', 'Invalid or missing API key');
  }
  await next();
});

function parseBookId(raw: string): number {
  if (!/^\d{1,15}$/.test(raw)) {
    throw new AppError(400, 'INVALID_ID', 'Book id must be a positive integer');
  }
  const id = Number(raw);
  if (!Number.isSafeInteger(id) || id <= 0) {
    throw new AppError(400, 'INVALID_ID', 'Book id must be a positive integer');
  }
  return id;
}

function parsePositiveIntQuery(raw: string | undefined, fallback: number, min: number, max: number): number {
  if (raw === undefined || raw === '') return fallback;
  const value = Number(raw);
  if (!Number.isFinite(value)) return fallback;
  return Math.min(max, Math.max(min, Math.floor(value)));
}

const SORT_VALUES: ReadonlySet<NonNullable<SearchParams['sort']>> = new Set([
  'relevance',
  'newest',
  'oldest',
  'duration_asc',
  'duration_desc',
]);

function parseSort(raw: string | undefined): SearchParams['sort'] | undefined {
  if (!raw) return undefined;
  return SORT_VALUES.has(raw as NonNullable<SearchParams['sort']>)
    ? (raw as NonNullable<SearchParams['sort']>)
    : undefined;
}

app.get('/', (c) => {
  return c.json({
    name: 'abooks-backend',
    version: '0.1.0',
    endpoints: [
      'GET /api/health',
      'GET /api/search?q=&limit=&offset=&genre=&sort=',
      'GET /api/genres',
      'GET /api/books/:id',
      'GET /api/books/:id/manifest?voice=',
    ],
  });
});

app.get('/api/health', (c) => {
  try {
    const catalog = getCatalogMeta();
    return c.json({ ok: true, service: 'abooks-backend', catalog });
  } catch (error) {
    if (error instanceof AppError) {
      return c.json(
        { ok: false, service: 'abooks-backend', error: { code: error.code, message: error.message } },
        error.status as ContentfulStatusCode,
      );
    }
    throw error;
  }
});

app.get('/api/search', (c) => {
  const q = (c.req.query('q') || '').trim().slice(0, 200);
  const limit = parsePositiveIntQuery(c.req.query('limit'), 20, 1, 50);
  let offset = parsePositiveIntQuery(c.req.query('offset'), 0, 0, 1_000_000);
  const pageRaw = c.req.query('page');
  if (c.req.query('offset') === undefined && pageRaw !== undefined) {
    const page = parsePositiveIntQuery(pageRaw, 1, 1, 100_000);
    offset = (page - 1) * limit;
  }
  const genre = (c.req.query('genre') || '').trim().slice(0, 100) || undefined;
  const sort = parseSort(c.req.query('sort'));

  const result = searchBooks({ q, limit, offset, genre, sort });
  return c.json({ query: q, ...result });
});

app.get('/api/genres', (c) => {
  return c.json({ items: listGenres() });
});

app.get('/api/books/:id', (c) => {
  const id = parseBookId(c.req.param('id'));
  const book = getBookById(id);
  if (!book) {
    throw new AppError(404, 'BOOK_NOT_FOUND', `Book ${id} was not found in the catalog`);
  }
  return c.json(book);
});

app.get('/api/books/:id/manifest', async (c) => {
  const id = parseBookId(c.req.param('id'));
  const voiceRaw = c.req.query('voice');
  let voiceId: number | undefined;
  if (voiceRaw !== undefined && voiceRaw !== '') {
    if (!/^\d{1,6}$/.test(voiceRaw)) {
      throw new AppError(400, 'INVALID_REQUEST', 'The voice parameter must be a positive integer');
    }
    voiceId = Number(voiceRaw);
  }

  const manifest = await resolveManifest(id, voiceId);
  c.header('Cache-Control', 'public, max-age=60');
  return c.json(manifest);
});

app.notFound((c) => {
  return c.json({ error: { code: 'NOT_FOUND', message: 'Route not found' } }, 404);
});

app.onError((error, c) => {
  if (error instanceof AppError) {
    return c.json({ error: { code: error.code, message: error.message } }, error.status as ContentfulStatusCode);
  }
  console.error('[api] unhandled error:', error);
  return c.json({ error: { code: 'INTERNAL_ERROR', message: 'Internal server error' } }, 500);
});
