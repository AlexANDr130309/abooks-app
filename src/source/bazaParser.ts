import { getConfig } from '../config.js';
import type { CatalogBookInput, ManifestTrack } from '../types.js';
import {
  normalizeSpace,
  parseAddedDate,
  parseBitrateKbps,
  parseDurationSec,
  parseSizeBytes,
  parseYear,
  splitListText,
  stripTags,
  truncateText,
} from '../utils/text.js';
import { extractExpiresAt, parsePlaylist } from './playlistDecoder.js';

const LISTING_DESCRIPTION_MAX_LENGTH = 180;
const BOOK_DESCRIPTION_MAX_LENGTH = 1000;

export interface ListingPage {
  items: CatalogBookInput[];
  totalPages: number | null;
}

export interface ParsedVoice {
  voiceId: number;
  narrator: string | null;
  tracks: ManifestTrack[];
  expiresAt: number | null;
}

export interface ParsedBookMetadata {
  authors: string[];
  author: string;
  narrators: string[];
  narrator: string;
  genres: string;
  genreList: string[];
  primaryGenre: string | null;
  primaryGenreSlug: string | null;
  cycle: string | null;
  cycleNumber: number | null;
  durationSec: number | null;
  year: number | null;
  bitrateKbps: number | null;
  sizeBytes: number | null;
  coverUrl: string | null;
  description: string | null;
  addedDate: string | null;
}

export interface ParsedBookPage {
  metadata: ParsedBookMetadata;
  voices: ParsedVoice[];
}

interface Anchor {
  text: string;
  href: string;
}

function toAbsoluteUrl(href: string, baseUrl: string): string {
  if (/^https?:\/\//i.test(href)) return href;
  if (href.startsWith('//')) return `https:${href}`;
  return new URL(href.startsWith('/') ? href : `/${href}`, `${baseUrl.replace(/\/+$/, '')}/`).href;
}

function extractAnchors(html: string): Anchor[] {
  const anchors: Anchor[] = [];
  const re = /<a\b[^>]*href=["']([^"']+)["'][^>]*>([\s\S]*?)<\/a>/gi;
  let match: RegExpExecArray | null;
  while ((match = re.exec(html)) !== null) {
    const text = stripTags(match[2]);
    if (text) anchors.push({ text, href: match[1] });
  }
  return anchors;
}

function escapeRegExp(value: string): string {
  return value.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

/** Extracts the inner HTML of an <li> whose label is e.g. "Автор:". */
function extractLabelLi(html: string, label: string): string | null {
  const re = new RegExp(`<li[^>]*>\\s*${escapeRegExp(label)}\\s*:?\\s*([\\s\\S]*?)<\\/li>`, 'i');
  return html.match(re)?.[1] ?? null;
}

function extractLabelText(html: string, label: string): string | null {
  const inner = extractLabelLi(html, label);
  if (inner === null) return null;
  const text = stripTags(inner);
  return text || null;
}

function parsePeople(innerHtml: string | null): { display: string; list: string[] } {
  if (!innerHtml) return { display: '', list: [] };
  const anchors = extractAnchors(innerHtml).map((a) => a.text);
  const display = stripTags(innerHtml);
  const list = anchors.length > 0 ? anchors : splitListText(display);
  return { display, list };
}

function parseGenreInfo(innerHtml: string | null, baseUrl: string): {
  display: string;
  list: string[];
  primary: string | null;
  primarySlug: string | null;
} {
  if (!innerHtml) return { display: '', list: [], primary: null, primarySlug: null };
  const anchors = extractAnchors(innerHtml);
  const display = stripTags(innerHtml);
  const list = anchors.length > 0 ? anchors.map((a) => a.text) : splitListText(display);
  let primarySlug: string | null = null;
  if (anchors.length > 0) {
    try {
      const path = new URL(toAbsoluteUrl(anchors[0].href, baseUrl)).pathname;
      primarySlug = path.split('/').filter(Boolean)[0] ?? null;
    } catch {
      primarySlug = null;
    }
  }
  return {
    display,
    list,
    primary: list[0] ?? null,
    primarySlug,
  };
}

function parseCycle(innerHtml: string | null): { cycle: string | null; cycleNumber: number | null } {
  if (!innerHtml) return { cycle: null, cycleNumber: null };
  const text = stripTags(innerHtml);
  if (!text) return { cycle: null, cycleNumber: null };
  const match = text.match(/^(.*?)\s*\((\d+)\)\s*$/);
  if (match) {
    return {
      cycle: normalizeSpace(match[1]) || null,
      cycleNumber: Number(match[2]),
    };
  }
  return { cycle: text, cycleNumber: null };
}

function extractImageUrl(html: string, baseUrl: string): string | null {
  const tag = html.match(/<img\b[^>]*>/i)?.[0];
  if (!tag) return null;
  const src = tag.match(/(?:data-src|src)=["']([^"']+)["']/i)?.[1];
  if (!src) return null;
  try {
    return toAbsoluteUrl(src, baseUrl);
  } catch {
    return null;
  }
}

function extractDescription(html: string, maxLength: number): string | null {
  const inner = html.match(/<div class="short-text">([\s\S]*?)<\/div>/i)?.[1];
  if (!inner) return null;
  let text = stripTags(inner);
  text = text.replace(/^Прежде чем скачать аудиокнигу[\s\S]*?описание:\s*/i, '');
  text = normalizeSpace(text);
  return text ? truncateText(text, maxLength) : null;
}

function extractBlock(html: string, className: string): string | null {
  const re = new RegExp(`<div class="${escapeRegExp(className)}">([\\s\\S]*?)<\\/div>`, 'i');
  return html.match(re)?.[1] ?? null;
}

function parseListingBlock(block: string, baseUrl: string): CatalogBookInput | null {
  const titleHtml = extractBlock(block, 'short-title') ?? block;
  const titleLink = titleHtml.match(/<a\b[^>]*href=["']([^"']+)["'][^>]*>([\s\S]*?)<\/a>/i);
  if (!titleLink) return null;

  const pageUrl = toAbsoluteUrl(titleLink[1], baseUrl);
  const title = stripTags(titleLink[2]);
  if (!title) return null;

  let pagePath: string;
  let idMatch: RegExpMatchArray | null;
  try {
    const url = new URL(pageUrl);
    pagePath = url.pathname;
    idMatch = pagePath.match(/\/(\d+)-[^/]*\.html$/i);
  } catch {
    return null;
  }
  if (!idMatch) return null;
  const id = Number(idMatch[1]);
  if (!Number.isFinite(id)) return null;

  const authorInfo = parsePeople(extractLabelLi(block, 'Автор'));
  const narratorInfo = parsePeople(extractLabelLi(block, 'Читает'));
  const genreInfo = parseGenreInfo(extractLabelLi(block, 'Жанр'), baseUrl);
  const cycleInfo = parseCycle(extractLabelLi(block, 'Цикл'));
  const durationSec = parseDurationSec(extractLabelText(block, 'Длительность'));
  const year = parseYear(extractLabelText(block, 'Год'));
  const addedDate = parseAddedDate(extractLabelText(block, 'Добавлена'));

  const imgBlock = extractBlock(block, 'short-img') ?? block;
  const coverUrl = extractImageUrl(imgBlock, baseUrl);
  const description = extractDescription(block, LISTING_DESCRIPTION_MAX_LENGTH);

  return {
    id,
    title,
    author: authorInfo.display,
    authors: authorInfo.list,
    narrator: narratorInfo.display,
    narrators: narratorInfo.list,
    genres: genreInfo.display,
    genreList: genreInfo.list,
    primaryGenre: genreInfo.primary,
    primaryGenreSlug: genreInfo.primarySlug,
    cycle: cycleInfo.cycle,
    cycleNumber: cycleInfo.cycleNumber,
    durationSec,
    year,
    bitrateKbps: null,
    sizeBytes: null,
    coverUrl,
    pageUrl,
    pagePath,
    description,
    addedDate,
  };
}

export function parseListingPage(html: string, baseUrl = getConfig().baseUrl): ListingPage {
  const start = html.indexOf('<div id="dle-content">');
  const contentHtml = start >= 0 ? html.slice(start) : html;

  const blocks = contentHtml.split(/<div class="short">/i).slice(1);
  const items: CatalogBookInput[] = [];
  const seen = new Set<number>();
  for (const chunk of blocks) {
    const block = chunk.split(/<div class="short-bottom">/i)[0] ?? chunk;
    const item = parseListingBlock(block, baseUrl);
    if (item && !seen.has(item.id)) {
      seen.add(item.id);
      items.push(item);
    }
  }

  let totalPages: number | null = null;
  const pageRe = /\/page\/(\d+)\//g;
  let match: RegExpExecArray | null;
  while ((match = pageRe.exec(html)) !== null) {
    const page = Number(match[1]);
    if (Number.isFinite(page) && (totalPages === null || page > totalPages)) totalPages = page;
  }

  return { items, totalPages };
}

export function parseBookPage(html: string, baseUrl = getConfig().baseUrl): ParsedBookPage {
  const fullItems = html.match(/<ul[^>]*class=["'][^"']*full-items[^"']*["'][^>]*>([\s\S]*?)<\/ul>/i)?.[1] ?? html;

  const authorInfo = parsePeople(extractLabelLi(fullItems, 'Автор'));
  const narratorInfo = parsePeople(extractLabelLi(fullItems, 'Читает'));
  const genreInfo = parseGenreInfo(extractLabelLi(fullItems, 'Жанр'), baseUrl);
  const cycleInfo = parseCycle(extractLabelLi(fullItems, 'Цикл'));

  const pageText = stripTags(fullItems);
  const durationSec = parseDurationSec(extractLabelText(fullItems, 'Длительность'));
  const year = parseYear(extractLabelText(fullItems, 'Год'));
  const addedDate = parseAddedDate(extractLabelText(fullItems, 'Добавлена'));
  const sizeBytes = parseSizeBytes(pageText);
  const bitrateKbps = parseBitrateKbps(pageText);
  const fullImgBlock = html.match(/<div class="full-img">([\s\S]*?)<\/div>/i)?.[1] ?? '';
  const coverUrl = extractImageUrl(fullImgBlock, baseUrl);
  const description = extractDescription(html, BOOK_DESCRIPTION_MAX_LENGTH);

  const metadata: ParsedBookMetadata = {
    author: authorInfo.display,
    authors: authorInfo.list,
    narrator: narratorInfo.display,
    narrators: narratorInfo.list,
    genres: genreInfo.display,
    genreList: genreInfo.list,
    primaryGenre: genreInfo.primary,
    primaryGenreSlug: genreInfo.primarySlug,
    cycle: cycleInfo.cycle,
    cycleNumber: cycleInfo.cycleNumber,
    durationSec,
    year,
    bitrateKbps,
    sizeBytes,
    coverUrl,
    description,
    addedDate,
  };

  const voices = parseVoices(html);
  return { metadata, voices };
}

function parseNarratorFromSection(sectionHtml: string): string | null {
  const match = sectionHtml.match(/Озвучивает:\s*([\s\S]*?)(?:<br\b|<\/section>|<center\b|<div\b|$)/i);
  if (!match) return null;
  const text = stripTags(match[1]);
  return text || null;
}

function parseVoices(html: string): ParsedVoice[] {
  const voices: ParsedVoice[] = [];
  const seen = new Set<number>();

  const sectionRe = /<section\b[^>]*id=["']content-tab(\d+)["'][^>]*>([\s\S]*?)<\/section>/gi;
  let sectionMatch: RegExpExecArray | null;
  while ((sectionMatch = sectionRe.exec(html)) !== null) {
    const tabNumber = Number(sectionMatch[1]);
    const sectionHtml = sectionMatch[2];
    const rawMatch = sectionHtml.match(/strDecode\(\s*["']([^"']+)["']\s*\)/i);
    if (!rawMatch) continue;

    const tracks = parsePlaylist(rawMatch[1]);
    if (tracks.length === 0) continue;

    const voiceMatch = sectionHtml.match(/data-voice=["']?(\d+)/i);
    const voiceId = voiceMatch ? Number(voiceMatch[1]) : tabNumber;
    if (seen.has(voiceId)) continue;
    seen.add(voiceId);

    voices.push({
      voiceId,
      narrator: parseNarratorFromSection(sectionHtml),
      tracks,
      expiresAt: extractExpiresAt(tracks),
    });
  }

  if (voices.length > 0) return voices;

  // Fallback for markup changes: buttons followed by a strDecode() call in the same block.
  const fallbackRe = /data-voice=["']?(\d+)[\s\S]{0,20000}?strDecode\(\s*["']([^"']+)["']\s*\)/gi;
  let fallbackMatch: RegExpExecArray | null;
  while ((fallbackMatch = fallbackRe.exec(html)) !== null) {
    const voiceId = Number(fallbackMatch[1]);
    if (seen.has(voiceId)) continue;
    const tracks = parsePlaylist(fallbackMatch[2]);
    if (tracks.length === 0) continue;
    seen.add(voiceId);

    const betweenStart = Math.max(0, fallbackMatch.index - 200);
    const betweenEnd = fallbackMatch.index + fallbackMatch[0].length;
    const chunk = html.slice(betweenStart, betweenEnd);
    const narratorMatch = chunk.match(/Озвучивает:\s*([\s\S]*?)(?:<br\b|<center\b|<div\b|$)/i);
    voices.push({
      voiceId,
      narrator: narratorMatch ? stripTags(narratorMatch[1]) || null : null,
      tracks,
      expiresAt: extractExpiresAt(tracks),
    });
  }

  return voices;
}
