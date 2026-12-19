export type ErrorCode =
  | 'INVALID_REQUEST'
  | 'INVALID_ID'
  | 'NOT_FOUND'
  | 'BOOK_NOT_FOUND'
  | 'VOICE_NOT_FOUND'
  | 'MANIFEST_NOT_FOUND'
  | 'CATALOG_NOT_READY'
  | 'UPSTREAM_NOT_FOUND'
  | 'UPSTREAM_UNAVAILABLE'
  | 'UPSTREAM_PARSE_ERROR'
  | 'UNAUTHORIZED'
  | 'INTERNAL_ERROR';

export class AppError extends Error {
  readonly status: number;
  readonly code: ErrorCode;

  constructor(status: number, code: ErrorCode, message: string) {
    super(message);
    this.name = 'AppError';
    this.status = status;
    this.code = code;
  }
}

export class UpstreamError extends Error {
  readonly status: number | null;
  readonly retryable: boolean;

  constructor(message: string, status: number | null = null, retryable = true) {
    super(message);
    this.name = 'UpstreamError';
    this.status = status;
    this.retryable = retryable;
  }
}
