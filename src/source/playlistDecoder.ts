import type { ManifestTrack } from '../types.js';

/**
 * baza-knig.top encodes Playerjs playlists with a custom base64 alphabet.
 * The alphabet below was extracted from /player/decode.js (strDecode).
 * The site's script also strips every character outside the standard base64
 * set (including the leading "[{" and trailing "}]"), maps chars through this
 * alphabet, base64-decodes the bytes and decodes them as UTF-8.
 */
const CUSTOM_ALPHABET = 'Z83UhncLHApBrM7GvdqT4tNWRjemgak9oVzwK1PXDfY5bQOSlsF26yi0JCIuxE+/=';
const PAD_INDEX = 64;

export function decodeStrDecode(raw: string): string {
  const clean = raw.replace(/[^a-z0-9+/=]/gi, '');
  const bytes: number[] = [];

  for (let i = 0; i < clean.length; i += 4) {
    const e1 = indexOfChar(clean[i]);
    const e2 = indexOfChar(clean[i + 1]);
    const e3 = indexOfChar(clean[i + 2]);
    const e4 = indexOfChar(clean[i + 3]);

    const chr1 = ((e1 << 2) | (e2 >> 4)) & 0xff;
    const chr2 = (((e2 & 15) << 4) | (e3 >> 2)) & 0xff;
    const chr3 = (((e3 & 3) << 6) | e4) & 0xff;

    bytes.push(chr1);
    if (e3 !== PAD_INDEX) bytes.push(chr2);
    if (e4 !== PAD_INDEX) bytes.push(chr3);
  }

  return new TextDecoder('utf-8').decode(Uint8Array.from(bytes));
}

function indexOfChar(char: string | undefined): number {
  if (char === undefined) return PAD_INDEX;
  const index = CUSTOM_ALPHABET.indexOf(char);
  return index === -1 ? PAD_INDEX : index;
}

interface RawPlaylistItem {
  title?: unknown;
  file?: unknown;
}

/** Decodes the strDecode blob and returns playable HTTP(S) tracks. */
export function parsePlaylist(raw: string): ManifestTrack[] {
  let json: string;
  try {
    json = decodeStrDecode(raw);
  } catch {
    return [];
  }

  let parsed: unknown;
  try {
    parsed = JSON.parse(json);
  } catch {
    return [];
  }

  if (!Array.isArray(parsed)) return [];

  const tracks: ManifestTrack[] = [];
  for (const entry of parsed as RawPlaylistItem[]) {
    if (!entry || typeof entry.file !== 'string') continue;
    const url = entry.file.trim();
    if (!/^https?:\/\//i.test(url)) continue;
    tracks.push({
      index: tracks.length + 1,
      title: typeof entry.title === 'string' && entry.title.trim() ? entry.title.trim() : String(tracks.length + 1),
      url,
    });
  }
  return tracks;
}

/**
 * Signed CDN URLs contain a unix timestamp: /a/<hash>/<expiresAt>/<bookId>/<voice>/<n>.mp3.
 * Returns the earliest timestamp across all tracks, or null when none is present.
 */
export function extractExpiresAt(tracks: Pick<ManifestTrack, 'url'>[]): number | null {
  let earliest: number | null = null;
  for (const track of tracks) {
    const match = track.url.match(/\/a\/[0-9a-f]+\/(\d{10})\//i);
    if (!match) continue;
    const value = Number(match[1]);
    if (!Number.isFinite(value)) continue;
    if (earliest === null || value < earliest) earliest = value;
  }
  return earliest;
}
