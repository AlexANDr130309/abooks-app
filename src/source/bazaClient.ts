import { getConfig } from '../config.js';
import { UpstreamError } from '../errors.js';

const BROWSER_UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36';

export interface FetchOptions {
  timeoutMs?: number;
  retries?: number;
  signal?: AbortSignal;
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function describeError(error: unknown): string {
  if (error instanceof Error) {
    const cause = (error as Error & { cause?: { code?: string; message?: string } }).cause;
    if (cause && (cause.code || cause.message)) {
      return `${error.message} (${cause.code ?? cause.message})`;
    }
    return error.message;
  }
  return String(error);
}

export function absoluteUrl(pathOrUrl: string, baseUrl = getConfig().baseUrl): string {
  if (/^https?:\/\//i.test(pathOrUrl)) return pathOrUrl;
  return new URL(pathOrUrl.startsWith('/') ? pathOrUrl : `/${pathOrUrl}`, `${baseUrl}/`).href;
}

/** Fetches an HTML page from the upstream site with timeout and retries. */
export async function fetchBazaPage(pathOrUrl: string, options: FetchOptions = {}): Promise<string> {
  const config = getConfig();
  const url = absoluteUrl(pathOrUrl, config.baseUrl);
  const timeoutMs = options.timeoutMs ?? config.upstreamTimeoutMs;
  const retries = options.retries ?? 2;

  let lastError: unknown;
  for (let attempt = 0; attempt <= retries; attempt++) {
    try {
      const signal = options.signal
        ? AbortSignal.any([options.signal, AbortSignal.timeout(timeoutMs)])
        : AbortSignal.timeout(timeoutMs);
      const response = await fetch(url, {
        method: 'GET',
        redirect: 'follow',
        signal,
        headers: {
          'User-Agent': BROWSER_UA,
          Accept: 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8',
          'Accept-Language': 'ru-RU,ru;q=0.9,en;q=0.8',
        },
      });

      if (response.ok) {
        return await response.text();
      }

      const retryable = response.status === 429 || response.status >= 500;
      if (!retryable) {
        throw new UpstreamError(`Upstream responded with HTTP ${response.status}`, response.status, false);
      }
      lastError = new UpstreamError(`Upstream responded with HTTP ${response.status}`, response.status, true);
      // Drain body so the connection can be reused.
      await response.body?.cancel().catch(() => {});
    } catch (error) {
      if (error instanceof UpstreamError && !error.retryable) throw error;
      lastError = error;
    }

    if (attempt < retries) {
      await sleep(400 * 2 ** attempt + Math.floor(Math.random() * 200));
    }
  }

  if (lastError instanceof UpstreamError) {
    throw new UpstreamError(
      lastError.message,
      lastError.status,
      lastError.retryable,
    );
  }
  throw new UpstreamError(`Upstream request failed: ${describeError(lastError)}`, null, true);
}
