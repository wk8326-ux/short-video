import type {
  FavoriteRecord,
  MediaDetail,
  MediaItem,
  MediaSourceItem,
  PlayInfo,
  PreflightResult,
  QualityFilter,
  SortMode,
  SourceFilter,
  SourceSavePayload,
  WatchHistoryRecord,
} from "../types/media";

export class ApiError extends Error {
  status: number;
  retryAfterSeconds?: number;

  constructor(status: number, message: string, retryAfterSeconds?: number) {
    super(message);
    this.status = status;
    this.retryAfterSeconds = retryAfterSeconds;
  }
}

type UnauthorizedHandler = () => void;
let onUnauthorizedHandler: UnauthorizedHandler | null = null;

export function setUnauthorizedHandler(handler: UnauthorizedHandler | null): void {
  onUnauthorizedHandler = handler;
}

async function apiFetch<T>(
  input: string,
  init: RequestInit = {},
  options: { skipAuthRedirect?: boolean } = {},
): Promise<T> {
  const headers = new Headers(init.headers || {});
  if (init.body && typeof init.body === "string" && !headers.has("Content-Type")) {
    headers.set("Content-Type", "application/json");
  }
  const response = await fetch(input, {
    ...init,
    headers,
    credentials: "include",
    cache: init.cache ?? "no-store",
  });

  if (response.status === 401 && !options.skipAuthRedirect) {
    onUnauthorizedHandler?.();
    throw new ApiError(401, "登录已失效，请重新登录");
  }

  if (!response.ok) {
    let detail = `请求失败 (${response.status})`;
    try {
      const payload = (await response.json()) as { detail?: string };
      if (payload?.detail) detail = payload.detail;
    } catch {
      // ignore non-json error body
    }
    const retryAfter = response.headers.get("Retry-After");
    throw new ApiError(
      response.status,
      detail,
      retryAfter ? Math.max(1, Number(retryAfter)) : undefined,
    );
  }

  if (response.status === 204) {
    return undefined as T;
  }
  return (await response.json()) as T;
}

export function proxiedImageUrl(url: string | null | undefined, width?: number): string {
  if (!url) return "";
  if (url.startsWith("/api/v1/media/image-proxy")) {
    return width ? `${url}&w=${width}` : url;
  }
  if (url.startsWith("/")) return url;
  const params = new URLSearchParams({ url });
  if (width) params.set("w", String(width));
  return `/api/v1/media/image-proxy?${params.toString()}`;
}

export async function getAuthStatus(signal?: AbortSignal): Promise<{ authenticated: boolean }> {
  return apiFetch("/api/auth/status", { signal }, { skipAuthRedirect: true });
}

export async function login(password: string): Promise<{ authenticated: boolean; expiresIn?: number }> {
  return apiFetch(
    "/api/auth/login",
    {
      method: "POST",
      body: JSON.stringify({ password }),
    },
    { skipAuthRedirect: true },
  );
}

export async function logout(): Promise<void> {
  await apiFetch("/api/auth/logout", { method: "POST" }, { skipAuthRedirect: true });
}

export type ExploreResponse = {
  categories: string[];
  hero: MediaItem[];
  items: MediaItem[];
  total: number;
};

export async function fetchExplore(params: {
  category: string;
  sort: SortMode;
  quality: QualityFilter;
  limit?: number;
}): Promise<ExploreResponse> {
  const qs = new URLSearchParams({
    category: params.category,
    sort: params.sort,
    quality: params.quality,
    limit: String(params.limit ?? 90),
  });
  return apiFetch<ExploreResponse>(`/api/v1/media/explore?${qs.toString()}`);
}

export type SearchResponse = {
  query: string;
  items: MediaItem[];
  sources_queried: number;
  sources_completed: number;
  sources_failed: number;
};

export async function fetchSearch(
  query: string,
  sourceFilter: SourceFilter,
  signal?: AbortSignal,
): Promise<SearchResponse> {
  const qs = new URLSearchParams({
    q: query,
    source_filter: sourceFilter,
  });
  return apiFetch<SearchResponse>(`/api/v1/media/search?${qs.toString()}`, { signal });
}

export async function fetchDetail(itemId: string): Promise<MediaDetail> {
  const qs = new URLSearchParams({ id: itemId });
  return apiFetch<MediaDetail>(`/api/v1/media/detail?${qs.toString()}`);
}

export async function fetchPlayInfo(params: {
  itemId: string;
  routeId?: string | null;
  episode: number;
}): Promise<PlayInfo> {
  const qs = new URLSearchParams({
    item_id: params.itemId,
    episode: String(params.episode),
  });
  if (params.routeId) {
    qs.set("route_id", params.routeId);
  }
  return apiFetch<PlayInfo>(`/api/v1/media/play-info?${qs.toString()}`);
}

export async function fetchFavorites(): Promise<FavoriteRecord[]> {
  const data = await apiFetch<{ items: FavoriteRecord[] }>("/api/v1/favorites");
  return data.items;
}

export async function putFavorite(item: MediaItem): Promise<FavoriteRecord> {
  return apiFetch<FavoriteRecord>(`/api/v1/favorites/${encodeURIComponent(item.id)}`, {
    method: "PUT",
    body: JSON.stringify({
      title: item.title,
      poster_url: item.poster_url,
      category: item.category,
      year: item.year,
      rating: item.rating,
      quality_tag: item.quality_tag,
      meta: item,
    }),
  });
}

export async function deleteFavorite(itemId: string): Promise<void> {
  await apiFetch(`/api/v1/favorites/${encodeURIComponent(itemId)}`, {
    method: "DELETE",
  });
}

export async function fetchHistory(limit = 100): Promise<WatchHistoryRecord[]> {
  const data = await apiFetch<{ items: WatchHistoryRecord[] }>(`/api/v1/history?limit=${limit}`);
  return data.items;
}

export async function saveHistory(entry: {
  item: MediaItem;
  episode: number;
  episodesCount: number;
  positionSec: number;
  durationSec: number;
  routeId: string | null;
}): Promise<WatchHistoryRecord> {
  return apiFetch<WatchHistoryRecord>(`/api/v1/history/${encodeURIComponent(entry.item.id)}`, {
    method: "PUT",
    body: JSON.stringify({
      title: entry.item.title,
      poster_url: entry.item.poster_url,
      category: entry.item.category,
      episode: entry.episode,
      episodes_count: entry.episodesCount,
      position_sec: entry.positionSec,
      duration_sec: entry.durationSec,
      route_id: entry.routeId,
      meta: entry.item,
    }),
  });
}

export async function deleteHistoryItem(itemId: string): Promise<void> {
  await apiFetch(`/api/v1/history/${encodeURIComponent(itemId)}`, {
    method: "DELETE",
  });
}

export async function clearAllHistory(): Promise<void> {
  await apiFetch("/api/v1/history", { method: "DELETE" });
}

export async function fetchSources(): Promise<MediaSourceItem[]> {
  const data = await apiFetch<{ items: MediaSourceItem[] }>("/api/v1/sources");
  return data.items;
}

export async function createSource(payload: SourceSavePayload): Promise<MediaSourceItem> {
  return apiFetch<MediaSourceItem>("/api/v1/sources", {
    method: "POST",
    body: JSON.stringify(payload),
  });
}

export async function updateSource(
  sourceId: string,
  payload: SourceSavePayload,
): Promise<MediaSourceItem> {
  return apiFetch<MediaSourceItem>(`/api/v1/sources/${encodeURIComponent(sourceId)}`, {
    method: "PUT",
    body: JSON.stringify(payload),
  });
}

export async function deleteSource(sourceId: string): Promise<void> {
  await apiFetch(`/api/v1/sources/${encodeURIComponent(sourceId)}`, {
    method: "DELETE",
  });
}

export async function pingAllSources(): Promise<{ items: MediaSourceItem[] }> {
  return apiFetch<{ items: MediaSourceItem[] }>("/api/v1/sources/ping", {
    method: "POST",
  });
}

export async function preflightSource(payload: {
  provider: string;
  baseUrl: string;
  rootPath: string;
  token: string;
  anonymous: boolean;
}): Promise<PreflightResult> {
  return apiFetch<PreflightResult>("/api/v1/sources/preflight", {
    method: "POST",
    body: JSON.stringify(payload),
  });
}

export async function reportSourceFailure(sourceId: string): Promise<void> {
  await apiFetch(`/api/v1/sources/${encodeURIComponent(sourceId)}/report-failure`, {
    method: "POST",
  });
}

export async function importSourcesJson(payload: unknown): Promise<{ imported: number; items: MediaSourceItem[] }> {
  return apiFetch<{ imported: number; items: MediaSourceItem[] }>("/api/v1/sources/import", {
    method: "POST",
    body: JSON.stringify(payload),
  });
}
