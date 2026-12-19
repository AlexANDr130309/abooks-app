import { getConfig } from '../config.js';
import { getBookById } from '../db.js';
import { AppError, UpstreamError } from '../errors.js';
import type { BookSummary, ManifestResponse, ManifestVoice } from '../types.js';
import { fetchBazaPage } from './bazaClient.js';
import { parseBookPage, type ParsedBookPage } from './bazaParser.js';

interface CacheEntry {
  value: ParsedBookPage;
  fetchedAtMs: number;
  expiresAtMs: number;
}

const cache = new Map<number, CacheEntry>();
const CACHE_MAX_ENTRIES = 200;

function pruneCache(nowMs: number): void {
  for (const [key, entry] of cache) {
    if (entry.expiresAtMs <= nowMs) cache.delete(key);
  }
  while (cache.size > CACHE_MAX_ENTRIES) {
    const oldestKey = cache.keys().next().value;
    if (oldestKey === undefined) break;
    cache.delete(oldestKey);
  }
}

export function clearManifestCache(): void {
  cache.clear();
}

function mergeBook(book: BookSummary, parsed: ParsedBookPage): BookSummary {
  const meta = parsed.metadata;
  const authors = meta.authors.length > 0 ? meta.authors : book.authors;
  const narrators = meta.narrators.length > 0 ? meta.narrators : book.narrators;
  const genreList = meta.genreList.length > 0 ? meta.genreList : book.genreList;
  return {
    ...book,
    author: meta.author || authors.join(', ') || book.author,
    authors,
    narrator: meta.narrator || narrators.join(', ') || book.narrator,
    narrators,
    genres: meta.genres || genreList.join(', ') || book.genres,
    genreList,
    primaryGenre: meta.primaryGenre ?? book.primaryGenre,
    primaryGenreSlug: meta.primaryGenreSlug ?? book.primaryGenreSlug,
    cycle: meta.cycle ?? book.cycle,
    cycleNumber: meta.cycleNumber ?? book.cycleNumber,
    durationSec: meta.durationSec ?? book.durationSec,
    year: meta.year ?? book.year,
    bitrateKbps: meta.bitrateKbps ?? book.bitrateKbps,
    sizeBytes: meta.sizeBytes ?? book.sizeBytes,
    coverUrl: meta.coverUrl ?? book.coverUrl,
    description: meta.description ?? book.description,
    addedDate: meta.addedDate ?? book.addedDate,
  };
}

async function loadParsedPage(book: BookSummary): Promise<{ parsed: ParsedBookPage; cached: boolean }> {
  const config = getConfig();
  const nowMs = Date.now();
  pruneCache(nowMs);

  const hit = cache.get(book.id);
  if (hit && hit.expiresAtMs > nowMs) {
    return { parsed: hit.value, cached: true };
  }

  let html: string;
  try {
    html = await fetchBazaPage(book.pagePath || book.pageUrl, { timeoutMs: config.upstreamTimeoutMs, retries: 2 });
  } catch (error) {
    if (error instanceof UpstreamError) {
      if (error.status === 404 || error.status === 410) {
        throw new AppError(404, 'UPSTREAM_NOT_FOUND', 'Book page was not found on the upstream site');
      }
      throw new AppError(502, 'UPSTREAM_UNAVAILABLE', `Could not load book page from upstream: ${error.message}`);
    }
    throw new AppError(502, 'UPSTREAM_UNAVAILABLE', 'Could not load book page from upstream');
  }

  const parsed = parseBookPage(html, config.baseUrl);
  if (parsed.voices.length === 0) {
    throw new AppError(502, 'MANIFEST_NOT_FOUND', 'No playable audio tracks were found on the book page');
  }

  const minVoiceExpiry = parsed.voices
    .map((voice) => voice.expiresAt)
    .filter((value): value is number => typeof value === 'number')
    .reduce<number | null>((min, value) => (min === null || value < min ? value : min), null);

  let ttlMs = config.manifestCacheTtlMs;
  if (minVoiceExpiry !== null) {
    // Do not serve a cached manifest that expires within the next minute.
    ttlMs = Math.min(ttlMs, minVoiceExpiry * 1000 - nowMs - 60_000);
  }
  if (ttlMs > 0) {
    cache.set(book.id, {
      value: parsed,
      fetchedAtMs: nowMs,
      expiresAtMs: nowMs + ttlMs,
    });
  }

  return { parsed, cached: false };
}

export async function resolveManifest(bookId: number, voiceId?: number): Promise<ManifestResponse> {
  const catalogBook = getBookById(bookId);
  if (!catalogBook) {
    throw new AppError(404, 'BOOK_NOT_FOUND', `Book ${bookId} was not found in the catalog`);
  }

  const { parsed, cached } = await loadParsedPage(catalogBook);
  const book = mergeBook(catalogBook, parsed);

  const allVoices: ManifestVoice[] = parsed.voices.map((voice) => ({
    voiceId: voice.voiceId,
    narrator: voice.narrator ?? book.narrator ?? null,
    trackCount: voice.tracks.length,
    expiresAt: voice.expiresAt,
    tracks: voice.tracks,
  }));

  let voices = allVoices;
  if (voiceId !== undefined) {
    voices = allVoices.filter((voice) => voice.voiceId === voiceId);
    if (voices.length === 0) {
      const available = allVoices.map((voice) => voice.voiceId).join(', ');
      throw new AppError(404, 'VOICE_NOT_FOUND', `Voice ${voiceId} was not found. Available voices: ${available}`);
    }
  }

  const expiresAt = voices
    .map((voice) => voice.expiresAt)
    .filter((value): value is number => typeof value === 'number')
    .reduce<number | null>((min, value) => (min === null || value < min ? value : min), null);

  return {
    book,
    voices,
    expiresAt,
    resolvedAt: new Date().toISOString(),
    cached,
  };
}
