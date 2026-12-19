const NAMED_ENTITIES: Record<string, string> = {
  amp: '&',
  lt: '<',
  gt: '>',
  quot: '"',
  apos: "'",
  nbsp: ' ',
  laquo: '«',
  raquo: '»',
  mdash: '—',
  ndash: '–',
  hellip: '…',
  bull: '•',
  copy: '©',
  reg: '®',
  trade: '™',
  lsquo: '‘',
  rsquo: '’',
  ldquo: '“',
  rdquo: '”',
  times: '×',
  deg: '°',
  number: '#',
  plusmn: '±',
};

export function decodeHtmlEntities(input: string): string {
  return input.replace(/&(#x?[0-9a-fA-F]+|[a-zA-Z][a-zA-Z0-9]+);/g, (match, body: string) => {
    if (body.startsWith('#')) {
      const isHex = body[1] === 'x' || body[1] === 'X';
      const codePoint = Number.parseInt(body.slice(isHex ? 2 : 1), isHex ? 16 : 10);
      if (Number.isFinite(codePoint) && codePoint > 0 && codePoint <= 0x10ffff) {
        try {
          return String.fromCodePoint(codePoint);
        } catch {
          return match;
        }
      }
      return match;
    }
    const named = NAMED_ENTITIES[body.toLowerCase()];
    return named ?? match;
  });
}

export function normalizeSpace(input: string): string {
  return input.replace(/[\s\u00a0]+/g, ' ').trim();
}

export function stripTags(html: string): string {
  const withoutBlocks = html
    .replace(/<script\b[^>]*>[\s\S]*?<\/script>/gi, ' ')
    .replace(/<style\b[^>]*>[\s\S]*?<\/style>/gi, ' ')
    .replace(/<br\s*\/?>/gi, ' ')
    .replace(/<\/(?:p|div|li|section|h[1-6]|tr)>/gi, ' ')
    .replace(/<[^>]+>/g, '');
  return normalizeSpace(decodeHtmlEntities(withoutBlocks));
}

export function truncateText(input: string, maxLength: number): string {
  if (input.length <= maxLength) return input;
  return input.slice(0, maxLength).replace(/\s+\S*$/, '').trimEnd() + '…';
}

function pad2(value: number): string {
  return String(value).padStart(2, '0');
}

/** Parses HH:MM:SS (or HH:MM) into seconds. */
export function parseDurationSec(input: string | null | undefined): number | null {
  if (!input) return null;
  const match = input.match(/(\d{1,3}):(\d{1,2})(?::(\d{1,2}))?/);
  if (!match) return null;
  const a = Number(match[1]);
  const b = Number(match[2]);
  const c = match[3] !== undefined ? Number(match[3]) : 0;
  if (!Number.isFinite(a) || !Number.isFinite(b) || !Number.isFinite(c)) return null;
  return match[3] !== undefined ? a * 3600 + b * 60 + c : a * 3600 + b * 60;
}

/** Parses values like "411 Мб", "1.2 Гб", "930 MB" into bytes. */
export function parseSizeBytes(input: string | null | undefined): number | null {
  if (!input) return null;
  // The trailing look-ahead prevents "96 kb/s" (bitrate) from being parsed as a size.
  const match = input.match(/(\d+(?:[.,]\d+)?)\s*(гб|gb|мб|mb|кб|kb)(?![a-zа-я/])/i);
  if (!match) return null;
  const value = Number(match[1].replace(',', '.'));
  if (!Number.isFinite(value)) return null;
  const unit = match[2].toLowerCase();
  if (unit === 'гб' || unit === 'gb') return Math.round(value * 1024 ** 3);
  if (unit === 'мб' || unit === 'mb') return Math.round(value * 1024 ** 2);
  return Math.round(value * 1024);
}

/** Parses values like "96 kb/s", "128 kbps", "VBR 80–100 kbps" into kbps. */
export function parseBitrateKbps(input: string | null | undefined): number | null {
  if (!input) return null;
  const match = input.match(/(\d+)(?:\s*[-–—]\s*(\d+))?\s*(?:kb\/s|kbps|кб\/с|кбит\/с)/i);
  if (!match) return null;
  const first = Number(match[1]);
  const second = match[2] !== undefined ? Number(match[2]) : null;
  if (!Number.isFinite(first)) return null;
  return second !== null && Number.isFinite(second) ? Math.round((first + second) / 2) : first;
}

/** Parses "19.12.26", "19.12.2026" or "2026-12-19" into YYYY-MM-DD. */
export function parseAddedDate(input: string | null | undefined): string | null {
  if (!input) return null;
  const ru = input.match(/(\d{1,2})\.(\d{1,2})\.(\d{2,4})/);
  if (ru) {
    let year = Number(ru[3]);
    if (year < 100) year += year >= 70 ? 1900 : 2000;
    const month = Number(ru[2]);
    const day = Number(ru[1]);
    if (month >= 1 && month <= 12 && day >= 1 && day <= 31) {
      return `${year}-${pad2(month)}-${pad2(day)}`;
    }
  }
  const iso = input.match(/(\d{4})-(\d{2})-(\d{2})/);
  if (iso) return `${iso[1]}-${iso[2]}-${iso[3]}`;
  return null;
}

export function parseYear(input: string | null | undefined): number | null {
  if (!input) return null;
  const match = input.match(/\b(1[5-9]\d{2}|20\d{2}|21\d{2})\b/);
  return match ? Number(match[1]) : null;
}

export function splitListText(input: string): string[] {
  return input
    .split(',')
    .map((part) => normalizeSpace(part))
    .filter(Boolean);
}

export function lowerSearchText(parts: Array<string | null | undefined>): string {
  return parts
    .filter((part): part is string => Boolean(part))
    .join(' ')
    .toLowerCase()
    .replace(/\s+/g, ' ')
    .trim();
}
