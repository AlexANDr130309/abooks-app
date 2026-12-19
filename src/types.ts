export interface CatalogBookInput {
  id: number;
  title: string;
  author: string;
  authors: string[];
  narrator: string;
  narrators: string[];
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
  pageUrl: string;
  pagePath: string;
  description: string | null;
  addedDate: string | null;
}

export interface BookSummary extends CatalogBookInput {}

export interface SearchParams {
  q: string;
  limit: number;
  offset: number;
  genre?: string;
  sort?: 'relevance' | 'newest' | 'oldest' | 'duration_asc' | 'duration_desc';
}

export interface SearchResult {
  total: number;
  limit: number;
  offset: number;
  hasMore: boolean;
  items: BookSummary[];
}

export interface ManifestTrack {
  index: number;
  title: string;
  url: string;
}

export interface ManifestVoice {
  voiceId: number;
  narrator: string | null;
  trackCount: number;
  expiresAt: number | null;
  tracks: ManifestTrack[];
}

export interface ManifestResponse {
  book: BookSummary;
  voices: ManifestVoice[];
  expiresAt: number | null;
  resolvedAt: string;
  cached: boolean;
}
